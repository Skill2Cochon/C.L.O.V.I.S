"""La note interne des gestes ne doit jamais être dite par Clovis (bogue du 14/11 : « (Gestes faits : open_app → …) »).

Elle ne fait plus partie d'un message `assistant` ; elle reste disponible au modèle comme note du serveur jointe à la
demande du tour ; toute réponse émise, journalisée ou gardée en mémoire en est nettoyée."""
import json

import pytest

from clovis import agent as agent_module
from clovis import journal, llm, memory, phone

NOTE = "(Gestes faits : open_app → écran com.exemple.chat ; tap → écran com.exemple.chat ; type_text → fait)"


@pytest.fixture
def env(tmp_path, monkeypatch):
    monkeypatch.setattr(agent_module.time, "sleep", lambda seconds: None)
    screen = phone.Screen("com.exemple.chat", "Main", (phone.Element(1, "Fil de Zoé", "TextView", (10, 10)),),
                          1280, 2856)
    monkeypatch.setattr(phone, "read_screen", lambda token: screen)
    return tmp_path


def scripted(monkeypatch, replies, seen):
    queue = list(replies)

    def fake_chat(api_key, messages, tools, model=llm.DEFAULT_MODEL):
        seen.append(messages)
        return queue.pop(0) if queue else {"role": "assistant", "content": "Terminé."}

    monkeypatch.setattr(llm, "chat", fake_chat)


def read_call(call_id="c1"):
    return {"role": "assistant", "content": None, "tool_calls": [
        {"id": call_id, "type": "function", "function": {"name": "read_screen", "arguments": "{}"}}]}


def say(text):
    return {"role": "assistant", "content": text}


# ---------------------------------------------------------------- fonction pure

@pytest.mark.parametrize("raw,clean", [
    ("Message envoyé à Zoé.\n\n" + NOTE, "Message envoyé à Zoé."),
    ("C'est lu. (Gestes faits (les plus récents) : swipe → écran com.a.b ; read_screen → écran com.a.b) Voilà.",
     "C'est lu. Voilà."),
    ("Gestes DÉJÀ FAITS pour cette demande (ne les refais jamais) :\n- tap({\"index\": 3}) -> écran com.a.b\n"
     "Message envoyé à Zoé.", "Message envoyé à Zoé."),
    ("gestes faits : open_app → écran com.a.b\nJ'ai ouvert l'appli.", "J'ai ouvert l'appli."),
    ("J'ai fait open_app → écran com.exemple.chat ; tap → écran com.exemple.chat. Message envoyé.",
     "J'ai fait. Message envoyé."),
    ("Il est 10 h.", "Il est 10 h."),
    ("Le trajet A → B prend dix minutes.", "Le trajet A → B prend dix minutes."),
])
def test_clean_reply_removes_internal_notes(raw, clean):
    assert memory.clean_reply(raw) == clean


@pytest.mark.parametrize("raw", [NOTE, "  " + NOTE + "  ", "Gestes faits : tap → fait", "", None])
def test_reply_reduced_to_the_note_becomes_cest_fait(raw):
    assert memory.clean_reply(raw) == memory.EMPTY_REPLY == "C'est fait."


# ---------------------------------------------------------------- agent : sortie et historique

def test_emitted_reply_never_contains_the_note_even_if_the_model_writes_it(env, monkeypatch):
    seen, events = [], []
    scripted(monkeypatch, [read_call(), say("Message envoyé à Zoé.\n\n" + NOTE)], seen)
    j = journal.Journal(env / "journal", lambda: {"deepseek_key": "k"})
    mem = memory.Memory(env / "memory.json", lambda: {"deepseek_key": "k", "memory_mode": "off"}, journal_obj=j)
    clovis = agent_module.Agent(lambda: {"deepseek_key": "k"}, lambda kind, data: events.append((kind, data)),
                                memory=mem, journal_obj=j)
    clovis.handle("écris à Zoé")
    replies = [data["text"] for kind, data in events if kind == "reply"]
    assert replies == ["Message envoyé à Zoé."]
    on_disk = (env / "memory.json").read_text(encoding="utf-8")
    logged = "".join(path.read_text(encoding="utf-8") for path in (env / "journal").glob("*.jsonl"))
    assert all("Gestes" not in m["content"] for m in json.loads(on_disk)["history"])
    assert "Gestes faits" not in logged and "→" not in logged
    assert clovis._history[-1]["content"] == "Message envoyé à Zoé."
    assert "read_screen → écran com.exemple.chat" in clovis._history[-1]["_note"]


def test_history_sent_after_a_turn_with_gestures_has_no_assistant_note_but_keeps_the_info(env, monkeypatch):
    seen = []
    scripted(monkeypatch, [read_call(), say("C'est lu."), say("Rien d'autre.")], seen)
    clovis = agent_module.Agent(lambda: {"deepseek_key": "k"}, lambda kind, data: None)
    clovis.handle("lis l'écran")
    clovis.handle("autre chose ?")
    sent = seen[-1]
    assistants = [m for m in sent if m["role"] == "assistant"]
    assert assistants and all("Gestes" not in str(m.get("content")) and "→" not in str(m.get("content"))
                              for m in assistants)
    assert [m["role"] for m in sent[1:]] == ["user", "assistant", "user"]
    first_user = sent[1]["content"]
    assert first_user.startswith("lis l'écran") and "read_screen → écran com.exemple.chat" in first_user
    assert "note interne" in first_user.lower()
    assert sent[3]["content"] == "autre chose ?"
    assert not any(key.startswith("_") for m in sent for key in m)


def test_attached_note_with_list_content_stays_a_list():
    messages = [{"role": "user", "content": [{"type": "text", "text": "regarde"}], "_turn": "a-1"},
                {"role": "assistant", "content": "Vu.", "_turn": "a-1", "_note": "Gestes faits : tap → fait"}]
    out = memory.notes_in_context(messages)
    assert out[0]["content"][0] == {"type": "text", "text": "regarde"}
    assert "tap → fait" in out[0]["content"][-1]["text"] and out[1]["content"] == "Vu."
    assert messages[0]["content"] == [{"type": "text", "text": "regarde"}]  # copie, jamais de mutation


# ---------------------------------------------------------------- migration de memory.json

def test_old_memory_file_with_notes_is_cleaned_on_load_without_losing_history(tmp_path):
    path = tmp_path / "memory.json"
    old = {"version": 1, "topics": [], "history": [
        {"role": "user", "content": "écris à Zoé", "_turn": "x-1"},
        {"role": "assistant", "content": "Message envoyé à Zoé.\n\n" + NOTE, "_turn": "x-1"},
        {"role": "user", "content": "et maintenant ?", "_turn": "x-2"},
        {"role": "assistant", "content": NOTE, "_turn": "x-2"}]}
    path.write_text(json.dumps(old, ensure_ascii=False), encoding="utf-8")
    mem = memory.Memory(path, lambda: {"memory_mode": "off"})
    history = mem.load_history()
    assert [m["content"] for m in history] == ["écris à Zoé", "Message envoyé à Zoé.", "et maintenant ?",
                                               "C'est fait."]
    assert "open_app → écran com.exemple.chat" in history[1]["_note"]
    sent = memory.notes_in_context(history)
    assert "open_app → écran" in sent[0]["content"] and sent[1]["content"] == "Message envoyé à Zoé."
