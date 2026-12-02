# Génère les WAV du banc PhraseVoiceprintCheck (empreinte « formule entière », 1.26) avec la synthèse Windows
# (System.Speech, voix Hortense), 16 kHz mono 16 bits. Même technique que gen-wavs.ps1.
# Fichiers : hey-fr-NN.wav (« Hey Jarvis », 10 variantes débit / hauteur), name-fr-NN.wav (« Jarvis » seul, mêmes
# variantes), alone-learn-N.wav (3 « Jarvis » seuls d'apprentissage, autres variantes), ctx-N.wav (phrases ordinaires qui contiennent « Jarvis »), neg-calib.wav (~20 s de parole, comme la
# séance), neg-test-N.wav (~60 s de parole hors étalonnage). Textes inventés, aucune donnée privée.
# usage : powershell -File gen-wavs-phrase.ps1 -Out <dossier>
param([Parameter(Mandatory = $true)][string]$Out)
Add-Type -AssemblyName System.Speech
New-Item -ItemType Directory -Force -Path $Out | Out-Null
$format = New-Object System.Speech.AudioFormat.SpeechAudioFormatInfo(16000, [System.Speech.AudioFormat.AudioBitsPerSample]::Sixteen, [System.Speech.AudioFormat.AudioChannel]::Mono)

function Save-Ssml([string]$body, [string]$path) {
    $synth = New-Object System.Speech.Synthesis.SpeechSynthesizer
    $synth.SelectVoice('Microsoft Hortense Desktop')
    $synth.SetOutputToWaveFile($path, $format)
    $synth.SpeakSsml("<speak version='1.0' xml:lang='fr-FR' xmlns='http://www.w3.org/2001/10/synthesis'>$body</speak>")
    $synth.Dispose()
}

$variants = @(
    @('-25%', '-2st'), @('-10%', '+0st'), @('+0%', '+1st'), @('+10%', '-1st'), @('+25%', '+2st'),
    @('-18%', '+3st'), @('+5%', '-3st'), @('+18%', '+0st'), @('-5%', '+2st'), @('+30%', '-2st'))
for ($i = 0; $i -lt $variants.Count; $i++) {
    $r = $variants[$i][0]; $p = $variants[$i][1]
    Save-Ssml "<prosody rate='$r' pitch='$p'>Hey Jarvis</prosody>" (Join-Path $Out ("hey-fr-{0:00}.wav" -f $i))
    Save-Ssml "<prosody rate='$r' pitch='$p'>Jarvis</prosody>" (Join-Path $Out ("name-fr-{0:00}.wav" -f $i))
}
# 1.26 bis : 3 « Jarvis » seuls pour l'APPRENTISSAGE (négatifs de la séance), variantes absentes de la liste
# ci-dessus : les 10 name-fr-NN restent des « Jarvis » seuls jamais vus, pour la mesure.
$aloneLearn = @(@('-12%', '+1st'), @('+8%', '-2st'), @('+0%', '+3st'))
for ($i = 0; $i -lt $aloneLearn.Count; $i++) {
    $r = $aloneLearn[$i][0]; $p = $aloneLearn[$i][1]
    Save-Ssml "<prosody rate='$r' pitch='$p'>Jarvis</prosody>" (Join-Path $Out ("alone-learn-{0}.wav" -f $i))
}

$contexts = @("J'ai demandé à Jarvis de lancer la musique.", "C'est Jarvis qui l'a fait.", "Jarvis est lent ce matin.",
    "Elle et Jarvis sont partis.", "Et Jarvis, il en pense quoi ?")
for ($i = 0; $i -lt $contexts.Count; $i++) {
    Save-Ssml "<prosody rate='+0%'>$($contexts[$i])</prosody>" (Join-Path $Out ("ctx-{0}.wav" -f $i))
}

$calib = "Ce matin je me suis levé tôt pour aller au marché. J'arrive toujours un peu en retard mais le service est rapide. Le jardin derrière la maison est plein de fleurs, et il faudra penser à arroser demain soir. Un avis sur ce film ? Je vis à Paris depuis longtemps."
Save-Ssml "<prosody rate='+0%'>$calib</prosody>" (Join-Path $Out 'neg-calib.wav')
$tests = @(
    "Peux-tu me dire quel temps il fera demain à Bruxelles ? J'arrive dans dix minutes, je prends le train de huit heures. Hé, regarde, le service client a répondu très vite. Il y a un jardin public près de la gare.",
    "Paris est une très belle ville au printemps. Et alors, je vis seul depuis deux ans, mais je vois souvent mes amis. Eh bien, les jarres de confiture sont dans le placard. Appelle ma soeur et dis-lui que le rendez-vous est reporté.",
    "Quand j'arrive au bureau, je lis d'abord mes messages. Hé toi, un avis important a été publié ce matin sur le site. Le service de livraison passe entre midi et deux heures. Nous avons visité un vieux jardin plein de roses.",
    "Il faut acheter du pain, du lait et des légumes pour la semaine. Mon voisin vit à Paris et il arrive demain. Hey, ajoute un rappel pour le médecin, et mets la musique un peu moins fort s'il te plaît.")
for ($i = 0; $i -lt $tests.Count; $i++) {
    $rate = @('+0%', '+12%', '-8%', '+5%')[$i]
    Save-Ssml "<prosody rate='$rate'>$($tests[$i])</prosody>" (Join-Path $Out ("neg-test-{0}.wav" -f $i))
}
Write-Output "ok : $Out"
