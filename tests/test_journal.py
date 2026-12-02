"""Journal des conversations (cahier 1.15 §4.1-§4.2, décisions 2 et 3) : lignes, statuts, masquage, compaction."""
import json
import os
import time

import pytest

from jarvis import agent as agent_module
from jarvis import journal, llm, phone, policy, privacy

T0 = time.mktime((2026, 11, 14, 10, 0, 0, 0, 0, -1))
DAY = 86400


class Clock:
    def __init__(self, now=T0):
        self.now = now

    def __call__(self):
        return self.now


def make_journal(tmp_path, clock=None, **config):
    settings = {"journal_mode": "on", **config}
    return journal.Journal(tmp_path / "journal", lambda: settings, clock or Clock())


def lines_of(journal_obj, moment=T0):
    path = journal_obj.file_for(moment)
    if not path.exists():
        return []
    return [json.loads(line) for line in path.read_text(encoding="utf-8").splitlines() if line.strip()]


def all_lines(journal_obj):
    return [json.loads(line) for path in sorted(journal_obj.directory.glob("*.jsonl"))
            for line in path.read_text(encoding="utf-8").splitlines() if line.strip()]


# ---------------------------------------------------------------- écriture

def test_line_has_common_fields_and_drops_unknown_ones(tmp_path):
    j = make_journal(tmp_path)
    assert j.write("demande", {"turn": "ab12cd-1", "text": "Bonjour", "secret": "x"}, src="voix") is True
    [line] = lines_of(j)
    assert line == {"t": "2026-11-14T10:00:00", "kind": "demande", "topic": "", "src": "voix", "turn": "ab12cd-1",
                    "text": "Bonjour"}
    assert j.file_for(T0).name == "2026-11-14.jsonl"


def test_off_unknown_kind_or_no_directory_writes_nothing(tmp_path):
    assert make_journal(tmp_path, journal_mode="off").write("demande", {"text": "x"}) is False
    assert make_journal(tmp_path).write("inconnu", {"text": "x"}) is False
    assert journal.Journal(None, dict).write("demande", {"text": "x"}) is False
    assert not (tmp_path / "journal").exists() or not any((tmp_path / "journal").iterdir())


def test_texts_are_bounded_and_redacted(tmp_path):
    j = make_journal(tmp_path)
    j.write("demande", {"text": "a" * 5000})
    j.write("erreur", {"text": "Le code est 482913 " + "b" * 400})
    j.write("carte", {"summary": "SMS à +32 470 12 34 56 : « coucou »", "answer": "oui"})
    demande, erreur, carte = lines_of(j)
    assert len(demande["text"]) == 2000 and len(erreur["text"]) <= 300 and "482913" not in erreur["text"]
    assert "470 12 34 56" not in carte["summary"] and carte["answer"] == "oui"


@pytest.mark.skipif(os.name == "nt", reason="droits POSIX")
def test_files_are_private(tmp_path):
    j = make_journal(tmp_path)
    j.write("demande", {"text": "x"})
    assert (tmp_path / "journal").stat().st_mode & 0o777 == 0o700
    assert j.file_for(T0).stat().st_mode & 0o777 == 0o600


def test_copilot_event_api_for_step_s2(tmp_path):
    j = make_journal(tmp_path)
    assert journal.copilot_event("recu", "WhatsApp", "Marie", "") is False  # rien de configuré : inerte
    journal.configure(j)
    try:
        assert journal.copilot_event("pret", "WhatsApp", "Marie", "Marie propose 15 h, voir https://x.example.com")
        assert journal.copilot_event("inconnu", "WhatsApp", "Marie", "") is False
    finally:
        journal.configure(None)
    [line] = lines_of(j)
    assert line["kind"] == "copilote" and line["src"] == "copilote" and line["event"] == "pret"
    assert line["person"] == "Marie" and "https" not in line["summary"] and line["topic"] == ""


# ---------------------------------------------------------------- statuts des gestes (décision 3)

@pytest.mark.parametrize("tool,result,package,expected", [
    ("read_screen", "App au premier plan : com.whatsapp\n[1] TextView « Salut Paul »", "com.whatsapp",
     "écran com.whatsapp"),
    ("tap", "Fait. Nouvel écran :\nApp au premier plan : x", None, "écran inconnu"),
    ("list_notifications", "- com.whatsapp | Sam | Salut\n- org.x | Y | Z", None, "2 notifications"),
    ("list_notifications", "Aucune notification en attente.", None, "0 notifications"),
    ("find_contact", "Sam Dupont : +32470000000\nSam Martin : +32470000001", None, "2 contacts"),
    ("find_contact", "Aucun contact nommé exactement « x ». Noms proches (…) :\nSam : 1", None, "1 contacts"),
    ("find_contact", "Aucun contact trouvé pour « x ».", None, "0 contacts"),
    ("recall", "<<<RAPPEL-a>>>\nRappel :\n- 14/11 « a » : b\n- 13/11 « c » : d\n<<<FIN-RAPPEL-a>>>", None, "2 lignes"),
    ("call", "Appel lancé vers +32470000000.", None, "Appel lancé."),
    ("send_sms", "SMS envoyé à +32470000000.", None, "SMS envoyé."),
    ("wait", "Attente terminée.", None, "Attente terminée."),
    ("call", agent_module.REFUSED, None, "refusé"),
    ("tap", agent_module.NO_ANSWER, "com.whatsapp", "sans réponse"),
    ("tap", agent_module.NOT_RUN, None, "non exécuté"),
    ("open_app", "Erreur : app protégée (com.ing.banking). Jarvis ne l'ouvre pas.", None,
     "erreur : app protégée (com.ing.banking). Jarvis ne l'ouvre pas."),
    ("tap", "Erreur : l'écran a changé, l'élément [3] n'est plus le même. Écran actuel :\n[1] « Secret »", "p",
     "erreur : l'écran a changé, l'élément [3] n'est plus le même. Écran actuel :"),
])
def test_tool_status(tool, result, package, expected):
    assert journal.tool_status(tool, result, package) == expected
    assert len(journal.tool_status(tool, result, package)) <= 80


def test_gesture_args_keep_only_the_number_of_a_call():
    assert json.loads(journal.gesture_args("call", {"number": "+32470000000", "user_ordered": True,
                                                    "order_quote": "appelle Sam"})) == {"number": "+32470000000"}
    typed = json.loads(journal.gesture_args("type_text", {"text": "mon code est 482913", "clear": True}))
    assert "482913" not in typed["text"] and typed["clear"] is True
    assert "+32" not in journal.gesture_args("type_text", {"text": "appelle le +32 470 00 00 00"})
    assert len(journal.gesture_args("type_text", {"text": "x" * 1000})) <= 200


# ---------------------------------------------------------------- masquage (privacy.redact)

@pytest.mark.parametrize("text,hidden", [
    ("Ton code de vérification est 482913", "482913"),
    ("123 456 est votre code", "456"),
    ("le mot de passe est Soleil", "Soleil"),
    ("mon mdp : hunter", "hunter"),
    ("code wifi : maison2024", "maison2024"),
    ("carte 4970 1012 3456 7890", "3456"),
    ("IBAN BE71 0961 2345 6769 merci", "0961"),
    ("appelle le 0470 12 34 56", "12 34 56"),
    ("+32470123456", "470123456"),
    ("va sur https://exemple.com/a?b=1", "exemple"),
    ("regarde www.site.be", "site"),
    ("token de connexion ab12cd34ef", "ab12cd34ef"),
])
def test_redact_masks_secrets_numbers_and_links(text, hidden):
    masked = privacy.redact(text)
    assert hidden not in masked and privacy.MASK in masked


@pytest.mark.parametrize("text", ["Il est 16 h 30.", "Rendez-vous le 14/11/2026 à 15 h.", "J'ai 3 chats et 2 chiens.",
                                  "Envoie « Oui, 15 h me va. » à Marie", "en 2026, il fait beau", ""])
def test_redact_leaves_ordinary_text(text):
    assert privacy.redact(text) == text


# ---------------------------------------------------------------- l'agent écrit le journal

def make_screen(labels=("Rechercher", "Envoyer"), package="com.whatsapp"):
    elements = tuple(phone.Element(index=i + 1, label=label, kind="Button", center=(100, 100 * (i + 1)))
                     for i, label in enumerate(labels))
    return phone.Screen(package=package, activity="Main", elements=elements, width=1280, height=2856)


def tool_call(tool, call_id="c1", **args):
    return {"role": "assistant", "content": None,
            "tool_calls": [{"id": call_id, "type": "function", "function": {"name": tool, "arguments": json.dumps(args)}}]}


def scripted(monkeypatch, replies):
    queue = list(replies)

    def fake_chat(api_key, messages, tools, model=llm.DEFAULT_MODEL):
        item = queue.pop(0) if queue else {"role": "assistant", "content": "Terminé."}
        if isinstance(item, Exception):
            raise item
        return item

    monkeypatch.setattr(llm, "chat", fake_chat)


@pytest.fixture
def fake_phone(monkeypatch):
    screen = make_screen(labels=("Conversation secrète avec Zébulon", "Envoyer"))
    monkeypatch.setattr(phone, "read_screen", lambda token: screen)
    monkeypatch.setattr(phone, "tap", lambda token, x, y: None)
    monkeypatch.setattr(phone, "call", lambda number: None)
    monkeypatch.setattr(phone, "notifications", lambda: [
        {"packageName": "com.whatsapp", "title": "Zébulon", "content": "Rendez-vous secret à 8 h"}])
    monkeypatch.setattr(phone, "contacts", lambda: [{"name": "Zébulon Quixote", "number": "+32470998877"}])
    monkeypatch.setattr(agent_module.time, "sleep", lambda seconds: None)
    monkeypatch.setattr(agent_module, "CONFIRM_TIMEOUT_S", 0.05)


def run_agent(tmp_path, monkeypatch, replies, text="lis mes notifications", source="page", **config):
    clock = Clock()
    settings = {"deepseek_key": "k", "portal_token": "t", "confirm_mode": policy.CONFIRM_ALWAYS, **config}
    j = journal.Journal(tmp_path / "journal", lambda: settings, clock)
    events = []
    jarvis = agent_module.Agent(lambda: settings, lambda kind, data: events.append((kind, data)), clock,
                                journal_obj=j)
    scripted(monkeypatch, replies)
    jarvis.handle(text, (), source)
    return jarvis, events, lines_of(j)


def test_agent_writes_demande_gestes_carte_reponse_without_third_party_text(tmp_path, monkeypatch, fake_phone):
    _, _, lines = run_agent(tmp_path, monkeypatch, [
        tool_call("list_notifications"), tool_call("find_contact", name="Zébulon"), tool_call("read_screen"),
        tool_call("tap", index=2), {"role": "assistant", "content": "C'est lu. Tu veux répondre ?"}], source="voix")
    kinds = [line["kind"] for line in lines]
    # carte pendant le geste ; 2.0 : carte sans réponse = demande abandonnée (ligne « file ») et phrase fixe
    assert kinds == ["demande", "geste", "geste", "geste", "carte", "file", "geste", "reponse"]
    assert lines[0]["src"] == "voix" and lines[0]["text"] == "lis mes notifications"
    assert len({line["turn"] for line in lines}) == 1 and all(line["topic"] == "" for line in lines)
    assert [line["result"] for line in lines if line["kind"] == "geste"] == [
        "1 notifications", "1 contacts", "écran com.whatsapp", "sans réponse"]
    assert lines[4]["answer"] == "expiree" and lines[7]["expects_answer"] is False
    assert (lines[5]["event"], lines[5]["reason"]) == ("dropped", "sans_reponse")
    assert "répondre" not in lines[7]["text"]  # le modèle n'est plus rappelé après le délai
    text = json.dumps(lines, ensure_ascii=False)
    for leak in ("secret", "998877", "Quixote"):
        assert leak not in text


def test_agent_call_keeps_the_number_only_in_the_arguments(tmp_path, monkeypatch, fake_phone):
    _, _, lines = run_agent(tmp_path, monkeypatch, [
        tool_call("call", number="+32470998877", user_ordered=True, order_quote="appelle Zébulon")],
        text="Appelle Zébulon", confirm_mode=policy.CONFIRM_NEVER)
    geste = next(line for line in lines if line["kind"] == "geste")
    assert json.loads(geste["args"]) == {"number": "+32470998877"} and geste["result"] == "Appel lancé."
    others = [line for line in lines if line is not geste]
    assert "998877" not in json.dumps(others)


def test_agent_writes_an_error_line(tmp_path, monkeypatch, fake_phone):
    _, events, lines = run_agent(tmp_path, monkeypatch, [llm.LLMError("DeepSeek injoignable.")])
    assert [line["kind"] for line in lines] == ["demande", "erreur"] and lines[1]["text"] == "DeepSeek injoignable."
    assert ("error", {"text": "DeepSeek injoignable."}) in events


def test_attachment_is_only_named_in_the_journal(tmp_path, monkeypatch, fake_phone):
    from jarvis import attachments
    monkeypatch.setattr(attachments, "UPLOAD_DIR", tmp_path / "uploads")
    saved = attachments.save_upload("note.txt", "text/plain", "contenu privé du fichier".encode())
    clock = Clock()
    j = journal.Journal(tmp_path / "journal", lambda: {"journal_mode": "on"}, clock)
    jarvis = agent_module.Agent(lambda: {"deepseek_key": "k"}, lambda k, d: None, clock, journal_obj=j)
    scripted(monkeypatch, [])
    jarvis.handle("résume", [saved.id])
    demande = lines_of(j)[0]
    assert demande["text"] == "résume [pièce jointe : note.txt]" and "privé" not in json.dumps(lines_of(j))


# ---------------------------------------------------------------- compaction et durée de vie (§4.2)

def write_raw(directory, day, lines):
    directory.mkdir(parents=True, exist_ok=True)
    path = directory / ("%s.jsonl" % day)
    path.write_text("".join(json.dumps(line, ensure_ascii=False) + "\n" for line in lines), encoding="utf-8")
    return path


def raw(kind, turn, t, **fields):
    return {"t": t, "kind": kind, "topic": "", "src": "page", "turn": turn, **fields}


def sujet(topic, t, status, turns, title="Météo", summary="L'utilisateur a demandé la météo."):
    return {"t": t, "kind": "sujet", "topic": topic, "src": "gardien", "title": title, "status": status,
            "summary": summary, "turns": turns}


def test_closed_topic_becomes_one_traite_line_at_its_first_place(tmp_path):
    directory = tmp_path / "journal"
    path = write_raw(directory, "2026-11-10", [
        raw("demande", "b-1", "2026-11-10T09:00:00", text="quel temps ?"),
        {"t": "2026-11-10T09:00:01", "kind": "copilote", "topic": "", "src": "copilote", "event": "recu"},
        raw("geste", "b-1", "2026-11-10T09:00:02", tool="read_screen", args="{}", result="écran x"),
        raw("reponse", "b-1", "2026-11-10T09:00:03", text="Il pleut.", expects_answer=False),
        sujet("s1", "2026-11-10T09:00:05", "traite", ["b-1"]),
        raw("demande", "b-2", "2026-11-10T10:00:00", text="et demain ?"),
        sujet("s2", "2026-11-10T10:00:05", "attente", ["b-2"]),
        "pas du json",
    ])
    j = make_journal(tmp_path, journal_raw_days=3)
    assert j.maintain(T0) == {"deleted": 0, "compacted": 1}
    lines = path.read_text(encoding="utf-8").splitlines()
    parsed = [json.loads(line) if line.startswith("{") else line for line in lines]
    assert [p["kind"] if isinstance(p, dict) else p for p in parsed] == [
        "traite", "copilote", "sujet", "demande", "sujet", '"pas du json"']
    assert parsed[0] == {"t": "2026-11-10T09:00:00", "kind": "traite", "topic": "s1", "src": "compaction",
                         "title": "Météo", "summary": "L'utilisateur a demandé la météo.",
                         "counts": {"demandes": 1, "reponses": 1, "gestes": 1}}
    assert j.maintain(T0) == {"deleted": 0, "compacted": 0}  # idempotent


def test_recent_close_and_open_topics_keep_their_detail(tmp_path):
    directory = tmp_path / "journal"
    lines = [raw("demande", "b-1", "2026-11-12T09:00:00", text="a"), sujet("s1", "2026-11-12T09:00:05", "traite",
                                                                          ["b-1"])]
    path = write_raw(directory, "2026-11-12", lines)
    before = path.read_text(encoding="utf-8")
    assert make_journal(tmp_path, journal_raw_days=3).maintain(T0)["compacted"] == 0
    assert path.read_text(encoding="utf-8") == before
    assert make_journal(tmp_path, journal_raw_days=0).maintain(T0)["compacted"] == 1


def test_topic_across_two_days_gives_one_traite_line_per_file(tmp_path):
    directory = tmp_path / "journal"
    first = write_raw(directory, "2026-11-08", [raw("demande", "b-1", "2026-11-08T23:59:00", text="a"),
                                                sujet("s1", "2026-11-08T23:59:30", "ouvert", ["b-1"])])
    second = write_raw(directory, "2026-11-09", [raw("demande", "b-2", "2026-11-09T00:01:00", text="b"),
                                                 raw("reponse", "b-2", "2026-11-09T00:01:05", text="c"),
                                                 sujet("s1", "2026-11-09T00:01:10", "sans_suite", ["b-2"])])
    assert make_journal(tmp_path).maintain(T0)["compacted"] == 2
    for path, counts in ((first, {"demandes": 1, "reponses": 0, "gestes": 0}),
                         (second, {"demandes": 1, "reponses": 1, "gestes": 0})):
        traite = [json.loads(line) for line in path.read_text(encoding="utf-8").splitlines()
                  if json.loads(line)["kind"] == "traite"]
        assert len(traite) == 1 and traite[0]["counts"] == counts and traite[0]["topic"] == "s1"


def test_old_files_are_deleted(tmp_path):
    directory = tmp_path / "journal"
    old = write_raw(directory, "2026-10-01", [raw("demande", "b-1", "2026-10-01T09:00:00", text="a")])
    kept = write_raw(directory, "2026-11-01", [raw("demande", "b-2", "2026-11-01T09:00:00", text="b")])
    (directory / "notes.txt").write_text("autre fichier", encoding="utf-8")
    assert make_journal(tmp_path, journal_days=30).maintain(T0)["deleted"] == 1
    assert not old.exists() and kept.exists() and (directory / "notes.txt").exists()


def test_journal_off_still_ages_files_out(tmp_path):
    directory = tmp_path / "journal"
    old = write_raw(directory, "2026-10-01", [raw("demande", "b-1", "2026-10-01T09:00:00", text="a")])
    assert make_journal(tmp_path, journal_mode="off", journal_days=10).maintain(T0)["deleted"] == 1
    assert not old.exists()


def test_without_topics_nothing_is_compacted(tmp_path):
    directory = tmp_path / "journal"
    path = write_raw(directory, "2026-11-01", [raw("demande", "b-1", "2026-11-01T09:00:00", text="a")])
    before = path.read_text(encoding="utf-8")
    assert make_journal(tmp_path, journal_raw_days=0).maintain(T0)["compacted"] == 0
    assert path.read_text(encoding="utf-8") == before


def test_assign_topics_uses_the_sujet_lines():
    events = [raw("demande", "b-1", "t"), raw("geste", "b-1", "t"), raw("demande", "b-2", "t"),
              sujet("s4", "t", "ouvert", ["b-1"])]
    assert [e["topic"] for e in journal.assign_topics(events)] == ["s4", "s4", "", "s4"]
    assert events[0]["topic"] == ""  # copie : l'entrée n'est pas modifiée


def test_maintenance_loop_stops_and_survives_errors(tmp_path):
    import threading

    class Broken(journal.Journal):
        def maintain(self, now=None):
            raise RuntimeError("panne")

    stop = threading.Event()
    stop.set()
    journal.maintenance_loop(Broken(tmp_path, dict), stop, period_s=0.01)  # rend la main sans lever


def test_maintenance_loop_runs_the_other_retention_jobs_and_survives_their_errors(tmp_path):
    # Relecture 1.15, défaut 5 : notes par personne et sujets sont purgés par le même fil de 6 h.
    import threading

    ran = []

    def broken():
        raise RuntimeError("panne")

    stop = threading.Event()
    stop.set()
    journal.maintenance_loop(make_journal(tmp_path), stop, period_s=0.01,
                             jobs=(lambda: ran.append("sujets"), broken, lambda: ran.append("personnes")))
    assert ran == ["sujets", "personnes"]


def test_server_retention_jobs_purge_old_topics_and_old_notes(tmp_path):
    from jarvis import memory, people, server
    clock = Clock()
    settings = {"memory_days": 1}
    mem = memory.Memory(tmp_path / "memory.json", lambda: settings, clock, launcher=lambda job: job())
    mem._apply(memory.Verdict("new", "Vieux", "traite", "r"), memory.Exchange("x-0", "page", T0, "q", "r", False))
    store = people.People(tmp_path / "people.json", lambda: settings, clock)
    store.add_note(people.resolve("Paul", "", "com.whatsapp", []), "WhatsApp", "Paul demande le budget.", "livre")
    clock.now += 2 * DAY
    for job in server.retention_jobs(mem, store):
        job()
    assert mem.topics() == [] and json.loads((tmp_path / "people.json").read_text(encoding="utf-8"))["people"] == {}
    assert server.retention_jobs(None, None) == ()
