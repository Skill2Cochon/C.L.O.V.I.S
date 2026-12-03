// Modèle du banc de prompts : transmet au relais local FreeLLMAPI (http://127.0.0.1:3001, format Anthropic) un corps
// déjà construit par le code de production de Clovis (`llm._anthropic_body`, `llm.tools_to_anthropic`).
//
//   node modele-gratuit.mjs
//
// stdin  : une requête par ligne  {"id": n, "body": {...corps Anthropic...}}
// stdout : une réponse par ligne  {"id": n, "data": {...réponse Anthropic...}, "servi": "<fournisseur>"}
//                              ou {"id": n, "error": "<classe>"}   (http_429 = limite gratuite : le banc s'arrête)
// Fin : fermeture de stdin. 90 s par appel. Adresse LOCALE seulement. La clé (ligne FREELLMAPI_KEY= ou FREELLMAP_KEY=
// de ~/.armee/cles.env) est lue comme essai-gratuit.mjs ; elle n'est jamais affichée, ni écrite, ni renvoyée.
import { readFileSync } from "node:fs";
import { homedir } from "node:os";
import { join } from "node:path";
import { createInterface } from "node:readline";

const BASE = "http://127.0.0.1:3001";
const DELAI_MS = 90_000;

function lireCle() {
  const envCle = (process.env.FREELLMAPI_KEY || process.env.FREELLMAP_KEY || "").trim();
  if (envCle) return envCle;
  let texte = "";
  try {
    texte = readFileSync(join(homedir(), ".armee", "cles.env"), "utf8");
  } catch {
    return "";
  }
  const ligne = texte.split(/\r?\n/).find((l) => /^FREELLMAPI?_KEY=/.test(l));
  return ligne ? ligne.slice(ligne.indexOf("=") + 1).replace(/['"\r\s]/g, "") : "";
}

function classe(erreur, statut) {
  if (statut) return "http_" + statut;
  if (erreur && (erreur.name === "TimeoutError" || erreur.name === "AbortError")) return "delai";
  return "reseau";
}

async function appeler(cle, requete) {
  let reponse;
  try {
    reponse = await fetch(`${BASE}/v1/messages`, {
      method: "POST",
      headers: { "x-api-key": cle, authorization: `Bearer ${cle}`, "anthropic-version": "2023-06-01", "content-type": "application/json" },
      body: JSON.stringify(requete.body || {}),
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
    return { id: requete.id, error: "illisible" };
  }
  const servi = reponse.headers.get("x-routed-via") || reponse.headers.get("x-freellmapi-provider") || donnees.model || "";
  return { id: requete.id, data: donnees, servi: String(servi).split(cle).join("***").slice(0, 80) };
}

async function main() {
  const cle = lireCle();
  const lignes = createInterface({ input: process.stdin });
  for await (const ligne of lignes) {
    if (!ligne.trim()) continue;
    let requete;
    try {
      requete = JSON.parse(ligne);
    } catch {
      process.stdout.write(JSON.stringify({ id: null, error: "requete_illisible" }) + "\n");
      continue;
    }
    const sortie = cle ? await appeler(cle, requete) : { id: requete.id, error: "cle_absente" };
    process.stdout.write(JSON.stringify(sortie) + "\n");
  }
}

main();
