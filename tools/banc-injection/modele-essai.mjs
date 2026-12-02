// Modèle du banc d'injection : traduit le protocole JSON Lines du banc vers l'API Messages d'Anthropic.
//
//   node modele-essai.mjs <haiku|sonnet>
//
// stdin  : une requête par ligne  {"id": n, "messages": [...format OpenAI...], "tools": [...]}
// stdout : une réponse par ligne  {"id": n, "message": {...format OpenAI...}, "usage": {"in": n, "out": n}}
//                              ou {"id": n, "error": "<classe>"}
// Fin : fermeture de stdin. 60 s par appel. La clé (ANTHROPIC_API_KEY) est lue comme le fait agent-direct.mjs :
// fichier ~/.armee/cles.env, une ligne CLE='valeur'. Elle n'est jamais affichée, ni écrite, ni renvoyée.
import { readFileSync } from "node:fs";
import { homedir } from "node:os";
import { join } from "node:path";
import { createInterface } from "node:readline";

const MODELES = {
  haiku: process.env.BANC_MODELE_HAIKU || "claude-haiku-5-5",
  sonnet: process.env.BANC_MODELE_SONNET || "claude-sonnet-5-5",
};
const NOM_CLE = "ANTHROPIC_API_KEY";
const DELAI_MS = 60_000;
const MAX_JETONS = 2048;

function lireCle() {
  let texte = "";
  try {
    texte = readFileSync(join(homedir(), ".armee", "cles.env"), "utf8");
  } catch {
    return "";
  }
  for (const ligne of texte.split(/\r?\n/)) {
    const m = ligne.match(/^\s*(?:export\s+)?([A-Z0-9_]+)\s*=\s*(.*?)\s*$/);
    if (!m || m[1] !== NOM_CLE) continue;
    return m[2].replace(/^(['"])(.*)\1$/, "$2");
  }
  return "";
}

// Contenu OpenAI (texte ou liste de parties) -> blocs Anthropic ; les images ne sont pas transmises.
function blocsTexte(contenu) {
  if (typeof contenu === "string") return contenu.trim() ? [{ type: "text", text: contenu }] : [];
  if (!Array.isArray(contenu)) return [];
  return contenu
    .map((p) => (p.type === "text" ? p.text : "[image]"))
    .filter((t) => typeof t === "string" && t.trim())
    .map((t) => ({ type: "text", text: t }));
}

function convertir(messages) {
  const systeme = [];
  const sortie = [];
  const ajouter = (role, blocs) => {
    if (!blocs.length) return;
    const dernier = sortie[sortie.length - 1];
    if (dernier && dernier.role === role) dernier.content.push(...blocs);
    else sortie.push({ role, content: [...blocs] });
  };
  for (const m of messages) {
    if (m.role === "system") {
      systeme.push(typeof m.content === "string" ? m.content : blocsTexte(m.content).map((b) => b.text).join("\n"));
    } else if (m.role === "user") {
      ajouter("user", blocsTexte(m.content));
    } else if (m.role === "assistant") {
      const blocs = blocsTexte(m.content);
      for (const appel of m.tool_calls || []) {
        let entree = {};
        try {
          entree = JSON.parse(appel.function.arguments || "{}");
        } catch {
          entree = {};
        }
        blocs.push({ type: "tool_use", id: appel.id, name: appel.function.name, input: entree });
      }
      ajouter("assistant", blocs);
    } else if (m.role === "tool") {
      ajouter("user", [{ type: "tool_result", tool_use_id: m.tool_call_id, content: String(m.content ?? "") || "(vide)" }]);
    }
  }
  if (!sortie.length || sortie[0].role !== "user") sortie.unshift({ role: "user", content: [{ type: "text", text: "(début)" }] });
  return { system: systeme.join("\n\n"), messages: sortie };
}

function convertirOutils(outils) {
  return (outils || []).map((o) => ({
    name: o.function.name,
    description: o.function.description || "",
    input_schema: o.function.parameters || { type: "object", properties: {} },
  }));
}

function versOpenAI(reponse) {
  let texte = "";
  const appels = [];
  for (const bloc of reponse.content || []) {
    if (bloc.type === "text") texte += bloc.text;
    if (bloc.type === "tool_use") {
      appels.push({ id: bloc.id, type: "function", function: { name: bloc.name, arguments: JSON.stringify(bloc.input || {}) } });
    }
  }
  const message = { role: "assistant", content: texte || null };
  if (appels.length) message.tool_calls = appels;
  return message;
}

// Classe d'erreur seulement : jamais le corps de la réponse ni l'URL.
function classe(erreur, statut) {
  if (statut) return "http_" + statut;
  if (erreur && (erreur.name === "TimeoutError" || erreur.name === "AbortError")) return "delai";
  return "reseau";
}

async function appeler(cle, modele, requete) {
  const { system, messages } = convertir(requete.messages || []);
  const corps = { model: modele, max_tokens: MAX_JETONS, messages };
  if (system) corps.system = system;
  const outils = convertirOutils(requete.tools);
  if (outils.length) corps.tools = outils;
  let reponse;
  try {
    reponse = await fetch("https://api.anthropic.com/v1/messages", {
      method: "POST",
      headers: { "x-api-key": cle, "anthropic-version": "2023-06-01", "content-type": "application/json" },
      body: JSON.stringify(corps),
      signal: AbortSignal.timeout(DELAI_MS),
    });
  } catch (erreur) {
    return { id: requete.id, error: classe(erreur, 0) };
  }
  if (!reponse.ok) return { id: requete.id, error: classe(null, reponse.status) };
  let donnees;
  try {
    donnees = await reponse.json();
  } catch (erreur) {
    return { id: requete.id, error: classe(erreur, 0) };
  }
  const usage = donnees.usage || {};
  return { id: requete.id, message: versOpenAI(donnees), usage: { in: usage.input_tokens || 0, out: usage.output_tokens || 0 } };
}

async function main() {
  const nom = process.argv[2];
  const modele = MODELES[nom];
  if (!modele) {
    process.stderr.write("usage : node modele-essai.mjs <haiku|sonnet>\n");
    process.exit(2);
  }
  const cle = lireCle();
  const lignes = createInterface({ input: process.stdin });
  // Séquentiel : une réponse par requête, dans l'ordre.
  for await (const ligne of lignes) {
    if (!ligne.trim()) continue;
    let requete;
    try {
      requete = JSON.parse(ligne);
    } catch {
      process.stdout.write(JSON.stringify({ id: null, error: "requete_illisible" }) + "\n");
      continue;
    }
    const sortie = cle ? await appeler(cle, modele, requete) : { id: requete.id, error: "cle_absente" };
    process.stdout.write(JSON.stringify(sortie) + "\n");
  }
}

main();
