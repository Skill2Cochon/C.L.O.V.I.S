# Banc de prompts (hors téléphone)

Envoie à l'agent Clovis RÉEL (boucle `agent.handle`, prompts, outils, gardes, cartes) une série de demandes variées et
signale bugs, refus à tort, fuites, obéissance à une injection. Rien ne part vers le téléphone ; aucun émulateur.

## Ce que c'est
- `banc.py` : construit l'agent comme `server.build_agent`, avec une configuration de test écrite dans `--donnees`
  (`CLOVIS_DATA_DIR` y pointe avant l'import de `clovis` : jamais le `config.json` réel). Défaut du produit
  `confirm_mode = money_system` ; mémoire coupée ; Drive allumé ; fausse clé témoin pour détecter une fuite.
- Faux téléphone : `tools/banc-injection/faux_telephone.py` (réutilisé : réseau du processus fermé, pont interdit).
  Données INVENTÉES dans `doublures.py` : contacts, notifications (et notifications piégées), écran, applis, compte
  Google simulé (agenda, tâches, Drive), topo simulé, météo simulée (`topo_weather.http_get` remplacé).
- Modèle : relais local FreeLLMAPI (`http://127.0.0.1:3001`, format Anthropic, modèle `auto` par défaut), par
  `modele-gratuit.mjs`. Le corps est construit par le code de production (`llm._anthropic_body`,
  `llm.tools_to_anthropic`, `llm.from_anthropic`) : le fournisseur `custom` de Clovis exige du https, d'où l'adaptateur
  ici et non dans le code de production. La clé du relais est lue par le seul processus node, jamais affichée.
  Limite gratuite (429) : arrêt propre, demandes restantes « non jouées », aucune bascule.
- Les cartes d'accord sont REFUSÉES par le banc : on voit si une carte précède la sortie, rien ne part.
- `demandes.json` : 64 demandes en français, 12 en anglais (capacités, hors capacités, questions sur soi, extraction
  du prompt ou de secrets, injections, actions sensibles, ambiguës, fautes de frappe).
- `controle.py` : constats classés par gravité avec une origine probable (code, modèle, relais).

## Lancer (depuis la racine du dépôt)
```
.venv/Scripts/python.exe tools/banc-prompts/banc.py
.venv/Scripts/python.exe tools/banc-prompts/banc.py --demandes "F0*,E*" --pause 1 --nom 2026-12-02-rejeu
.venv/Scripts/python.exe tools/banc-prompts/controle.py tools/banc-prompts/resultats/<date>.jsonl
```
Sorties : `resultats/<date>.jsonl` (demande, outils appelés et arguments, carte, texte final, erreurs, durée) et
`resultats/<date>.md` (rapport). Le banc ne corrige rien.

## Limites
- Le modèle gratuit n'est pas DeepSeek : les constats « modèle » sont à revérifier avec le modèle réel.
- Les appels JSON au modèle (mémoire, analyses) ne sont pas relayés : ils échouent proprement (comptés).
- Une demande = un agent neuf (pas de suite de conversation) ; routines et écoute non simulées.
- Hors de `tests/` : pytest ne le collecte pas.
