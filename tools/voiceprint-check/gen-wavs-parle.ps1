# Génère les WAV du banc PresenceVoiceprintCheck (porte G0 du mot « parle ») avec la synthèse Windows (System.Speech),
# 16 kHz mono 16 bits. Même technique que gen-wavs.ps1 ; neg-calib et neg-test-* sont identiques à ceux de gen-wavs.ps1.
# usage : powershell -File gen-wavs-parle.ps1 -Out <dossier>
param([Parameter(Mandatory = $true)][string]$Out)
Add-Type -AssemblyName System.Speech
New-Item -ItemType Directory -Force -Path $Out | Out-Null
$format = New-Object System.Speech.AudioFormat.SpeechAudioFormatInfo(16000, [System.Speech.AudioFormat.AudioBitsPerSample]::Sixteen, [System.Speech.AudioFormat.AudioChannel]::Mono)

function Save-Ssml([string]$voice, [string]$lang, [string]$body, [string]$path) {
    $synth = New-Object System.Speech.Synthesis.SpeechSynthesizer
    $synth.SelectVoice($voice)
    $synth.SetOutputToWaveFile($path, $format)
    $synth.SpeakSsml("<speak version='1.0' xml:lang='$lang' xmlns='http://www.w3.org/2001/10/synthesis'>$body</speak>")
    $synth.Dispose()
}

# (débit, hauteur) variés : 10 prononciations de « parle » (voix de référence)
$variants = @(
    @('-25%', '-2st'), @('-10%', '+0st'), @('+0%', '+1st'), @('+10%', '-1st'), @('+25%', '+2st'),
    @('-18%', '+3st'), @('+5%', '-3st'), @('+18%', '+0st'), @('-5%', '+2st'), @('+30%', '-2st'))
for ($i = 0; $i -lt $variants.Count; $i++) {
    $r = $variants[$i][0]; $p = $variants[$i][1]
    Save-Ssml 'Microsoft Hortense Desktop' 'fr-FR' "<prosody rate='$r' pitch='$p'>parle</prosody>" (Join-Path $Out ("pos-parle-{0:00}.wav" -f $i))
}

# « Jarvis, parle » d'une traite (banc PresenceVerifyCheck, forme à deux mots de l'étage 2)
$jp = @(@('+0%', '+0st'), @('+12%', '+1st'), @('-10%', '-1st'))
for ($i = 0; $i -lt $jp.Count; $i++) {
    Save-Ssml 'Microsoft Hortense Desktop' 'fr-FR' "<prosody rate='$($jp[$i][0])' pitch='$($jp[$i][1])'>Clovis, parle</prosody>" (Join-Path $Out ("pos-clovis-parle-{0}.wav" -f $i))
}

# autres voix : toutes les voix françaises installées autres que Hortense ; à défaut, Zira (voix anglaise) disant « parle »
$others = @()
$installed = (New-Object System.Speech.Synthesis.SpeechSynthesizer).GetInstalledVoices() | ForEach-Object { $_.VoiceInfo }
foreach ($v in $installed) {
    if ($v.Culture.Name -like 'fr*' -and $v.Name -ne 'Microsoft Hortense Desktop') { $others += ,@($v.Name, 'fr-FR') }
}
if ($others.Count -eq 0) { $others += ,@('Microsoft Zira Desktop', 'en-US') }
$n = 0
foreach ($o in $others) {
    Save-Ssml $o[0] $o[1] "<prosody rate='+0%'>parle</prosody>" (Join-Path $Out ("other-parle-{0}a.wav" -f $n))
    Save-Ssml $o[0] $o[1] "<prosody rate='-15%' pitch='+2st'>parle</prosody>" (Join-Path $Out ("other-parle-{0}b.wav" -f $n))
    $n++
}

# parole normale française, même voix, hors mot : MÊMES textes que gen-wavs.ps1
$calib = "Ce matin je me suis levé tôt pour aller au marché. J'arrive toujours un peu en retard mais le service est rapide. Le jardin derrière la maison est plein de fleurs, et il faudra penser à arroser demain soir. Un avis sur ce film ? Je vis à Paris depuis longtemps."
Save-Ssml 'Microsoft Hortense Desktop' 'fr-FR' "<prosody rate='+0%'>$calib</prosody>" (Join-Path $Out 'neg-calib.wav')
$tests = @(
    "Peux-tu me dire quel temps il fera demain à Bruxelles ? J'arrive dans dix minutes, je prends le train de huit heures. Le service client a répondu très vite. Il y a un jardin public près de la gare, et un avis de passage dans la boîte aux lettres.",
    "Paris est une très belle ville au printemps. Je vis seul depuis deux ans, mais je vois souvent mes amis. Les jarres de confiture sont dans le placard. Appelle ma soeur et dis-lui que le rendez-vous est reporté à jeudi après-midi.",
    "Quand j'arrive au bureau, je lis d'abord mes messages. Un avis important a été publié ce matin sur le site. Le service de livraison passe entre midi et deux heures. Nous avons visité un vieux jardin plein de roses et de lavande.",
    "Il faut acheter du pain, du lait et des légumes pour la semaine. Mon voisin vit à Paris et il arrive demain. Ajoute un rappel pour le médecin, et mets la musique un peu moins fort s'il te plaît. Quel service de streaming est le moins cher ?")
for ($i = 0; $i -lt $tests.Count; $i++) {
    $rate = @('+0%', '+12%', '-8%', '+5%')[$i]
    Save-Ssml 'Microsoft Hortense Desktop' 'fr-FR' "<prosody rate='$rate'>$($tests[$i])</prosody>" (Join-Path $Out ("neg-test-{0}.wav" -f $i))
}

# phrases de contexte avec des mots proches de « parle » : parle, parler, par là, perle, pâle, balle (informatif)
$context = @(
    "De quoi ça parle, ce livre ? On en parle demain. Il parle trop vite, je ne comprends rien.",
    "Je voudrais parler au directeur. Vous parlez anglais ? Tu parles beaucoup quand tu es fatigué.",
    "Elle porte une perle blanche. Le ciel est pâle ce matin. Il a lancé la balle par là, derrière la maison.",
    "Passe par là, il y a un parc, un parent, la part du gâteau. C'est parfait, quelle parole, elle arrête tout.")
for ($i = 0; $i -lt $context.Count; $i++) {
    $rate = @('+0%', '+8%', '-6%', '+3%')[$i]
    Save-Ssml 'Microsoft Hortense Desktop' 'fr-FR' "<prosody rate='$rate'>$($context[$i])</prosody>" (Join-Path $Out ("neg-context-{0}.wav" -f $i))
}
# 1.33 : commandes captées après le mot d'éveil, que CommandParle ne doit PAS prendre pour « parle » (banc PresenceVerifyCheck,
# fichiers cmd-neg-*) : prénoms en « pa… » seuls, « parle plus fort », abandons dits comme à voix basse ;
# du n° 13 au n° 19 (ajout du 19/11) : phrases courtes qui FINISSENT par « parle » (la grammaire fermée avale le mot de tête) :
# le banc les refuse parce que le texte de la dictée a au moins deux mots (CommandParle.replaces), pas parce que Vosk les refuse.
# L'ORDRE est lié à PresenceVerifyCheck.DICTATED_LONG : ne pas le changer sans changer ce tableau.
$cmdNeg = @('Paul', 'Pablo', 'Paola', 'Pascal', 'Paris', 'Pascale', 'Patrick', 'Parle plus fort', 'Parle moi de la météo',
    'Non, rien, oublie', 'Oublie', 'Jarvis, parle plus fort', 'Jarvis, Paul',
    'Ne parle', 'Non parle', 'On parle', 'Je parle', 'Tu parles', 'Le chien parle', 'Jarvis, ne parle')
for ($i = 0; $i -lt $cmdNeg.Count; $i++) {
    $rate = @('+0%', '-12%', '+10%')[$i % 3]
    Save-Ssml 'Microsoft Hortense Desktop' 'fr-FR' "<prosody rate='$rate'>$($cmdNeg[$i])</prosody>" (Join-Path $Out ("cmd-neg-{0:00}.wav" -f $i))
}
# « Jarvis » seul : sa fin (320 ms) + un bip + le mot reproduisent le début d'une commande (banc PresenceVerifyCheck, préambule)
Save-Ssml 'Microsoft Hortense Desktop' 'fr-FR' "<prosody rate='+0%'>Clovis</prosody>" (Join-Path $Out 'pre-clovis.wav')
Write-Output "ok : $Out"
