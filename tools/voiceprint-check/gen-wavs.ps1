# Génère les WAV du banc VoiceprintCheck avec la synthèse Windows (System.Speech), 16 kHz mono 16 bits.
# usage : powershell -File gen-wavs.ps1 -Out <dossier>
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

# (débit, hauteur) variés : 10 prononciations de « Jarvis »
$variants = @(
    @('-25%', '-2st'), @('-10%', '+0st'), @('+0%', '+1st'), @('+10%', '-1st'), @('+25%', '+2st'),
    @('-18%', '+3st'), @('+5%', '-3st'), @('+18%', '+0st'), @('-5%', '+2st'), @('+30%', '-2st'))
for ($i = 0; $i -lt $variants.Count; $i++) {
    $r = $variants[$i][0]; $p = $variants[$i][1]
    Save-Ssml 'Microsoft Hortense Desktop' 'fr-FR' "<prosody rate='$r' pitch='$p'>Jarvis</prosody>" (Join-Path $Out ("pos-fr-{0:00}.wav" -f $i))
}
# autre locuteur (anglais) : indicatif
Save-Ssml 'Microsoft Zira Desktop' 'en-US' "<prosody rate='+0%'>Jarvis</prosody>" (Join-Path $Out 'other-en-jarvis.wav')
Save-Ssml 'Microsoft Zira Desktop' 'en-US' "<prosody rate='-15%' pitch='+2st'>Jarvis</prosody>" (Join-Path $Out 'other-en-jarvis2.wav')

# parole normale française, même voix, hors mot d'éveil. calib = 20 s environ ; test-* = ~60 s hors étalonnage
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
Write-Output "ok : $Out"
