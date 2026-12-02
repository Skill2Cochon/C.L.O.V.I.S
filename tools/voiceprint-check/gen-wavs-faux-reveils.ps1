# Génère les WAV du banc de faux réveils (FalseWakeBench) avec la synthèse Windows (System.Speech, voix Hortense), 16 kHz
# mono 16 bits : (a) phrases ordinaires sans « Jarvis », (b) phrases avec « Jarvis » sans « Hey », (c) « Hey Jarvis ».
# Noms : Hortense__<cat>-<NN>-<débit>.wav (cat = a, b, c). Textes inventés, aucune donnée privée. Deux débits par phrase.
# usage : powershell -File gen-wavs-faux-reveils.ps1 -Out <dossier>
param([Parameter(Mandatory = $true)][string]$Out)
Add-Type -AssemblyName System.Speech
New-Item -ItemType Directory -Force -Path $Out | Out-Null
$format = New-Object System.Speech.AudioFormat.SpeechAudioFormatInfo(16000, [System.Speech.AudioFormat.AudioBitsPerSample]::Sixteen, [System.Speech.AudioFormat.AudioChannel]::Mono)

$a = @(
    "Il fait beau aujourd'hui et je vais marcher au parc",
    "Peux-tu me passer le sel s'il te plaît",
    "On se retrouve demain matin devant la gare",
    "Le train pour Bruxelles part dans dix minutes",
    "J'ai oublié mes clés sur la table de la cuisine",
    "Quelle heure est-il maintenant",
    "Il faudrait acheter du pain et du lait",
    "Mon frère travaille dans une banque depuis trois ans",
    "Ce film était vraiment long mais très beau",
    "Je n'ai pas encore décidé ce que je vais manger ce soir",
    "Tu as vu le match hier soir",
    "La réunion est reportée à jeudi après-midi",
    "Ferme la fenêtre, il commence à faire froid",
    "Elle a promis de rappeler avant la fin de la semaine",
    "Mets de la musique tranquille dans le salon",
    "Les enfants jouent dans le jardin depuis ce matin",
    "J'ai rendez-vous chez le dentiste mardi prochain",
    "Il y a beaucoup de circulation sur le périphérique",
    "Nous avons réservé une table pour huit heures",
    "Le service client ne répond jamais le lundi",
    "Pense à éteindre la lumière en partant",
    "Ma voisine m'a prêté son aspirateur",
    "Je crois que je vais prendre un café",
    "Le chat dort sur le canapé depuis midi"
)
$b = @(
    "Jarvis",
    "Jarvis, quelle heure est-il",
    "Jarvis, stop",
    "J'ai demandé à Jarvis",
    "C'est Jarvis qui l'a fait",
    "Jarvis est lent aujourd'hui",
    "Toi et Jarvis vous êtes sur le même téléphone",
    "Elle parle de Jarvis tout le temps",
    "Dis à Jarvis de se taire",
    "Jarvis, parle moins fort s'il te plaît",
    "Je trouve que Jarvis comprend bien",
    "Hier Jarvis a lu mes messages"
)
$c = @(
    "Hey Jarvis",
    "Hey Jarvis, quelle heure est-il",
    "Hey Jarvis, stop",
    "Hey Jarvis, parle",
    "Hey Jarvis, lis mes messages",
    "Hey Jarvis, il fait quel temps",
    "Hey Jarvis, rappelle-moi demain",
    "Hey Jarvis, mets de la musique",
    "Hey Jarvis, appelle ma mère",
    "Hey Jarvis, où est ma voiture",
    "Hey Jarvis, c'est moi",
    "Hey Jarvis, tu m'entends"
)
$rates = [ordered]@{ 'normal' = '+0%'; 'rapide' = '+20%' }
function Ssml([string]$text, [string]$rate) {
    $safe = [System.Security.SecurityElement]::Escape($text)
    return "<speak version='1.0' xml:lang='fr-FR' xmlns='http://www.w3.org/2001/10/synthesis'><prosody rate='$rate'>$safe</prosody></speak>"
}
function Save-All([string]$cat, [string[]]$texts) {
    for ($i = 0; $i -lt $texts.Count; $i++) {
        foreach ($r in $rates.Keys) {
            $synth = New-Object System.Speech.Synthesis.SpeechSynthesizer
            $synth.SelectVoice('Microsoft Hortense Desktop')
            $synth.SetOutputToWaveFile((Join-Path $Out ("Hortense__{0}-{1:00}-{2}.wav" -f $cat, ($i + 1), $r)), $format)
            $synth.SpeakSsml((Ssml $texts[$i] $rates[$r]))
            $synth.Dispose()
        }
    }
}
Save-All 'a' $a
Save-All 'b' $b
Save-All 'c' $c
Write-Output "ok : $Out"
