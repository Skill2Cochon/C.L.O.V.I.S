# Génère les WAV du banc TranscriberCheck avec la synthèse Windows (System.Speech), 16 kHz mono 16 bits.
# usage : powershell -File gen-wavs.ps1 -Out <dossier>
param([Parameter(Mandatory = $true)][string]$Out)
Add-Type -AssemblyName System.Speech
New-Item -ItemType Directory -Force -Path $Out | Out-Null
$format = New-Object System.Speech.AudioFormat.SpeechAudioFormatInfo(16000, [System.Speech.AudioFormat.AudioBitsPerSample]::Sixteen, [System.Speech.AudioFormat.AudioChannel]::Mono)
$phrases = [ordered]@{
    'cmd-1-heure'    = 'quelle heure est-il'
    'cmd-2-whatsapp' = 'ouvre WhatsApp'
    'cmd-3-lumiere'  = 'allume la lumière du salon'
    'cmd-4-message'  = 'envoie un message à Thomas'
    'cmd-5-clovis'   = 'Clovis quelle heure est-il'
    'ver-1-oui' = 'oui'
    'ver-2-non' = 'non'
    'ver-3-clovis-oui' = 'Clovis oui'
    'ver-4-accord' = 'd'accord'
    'ver-5-annule' = 'annule'
    'ver-6-heure' = 'quelle heure est-il'
    'ver-7-envoie' = 'envoie'
    'ver-8-stop' = 'stop'
}
foreach ($name in $phrases.Keys) {
    $synth = New-Object System.Speech.Synthesis.SpeechSynthesizer
    $synth.SelectVoice('Microsoft Hortense Desktop')
    $synth.SetOutputToWaveFile((Join-Path $Out "$name.wav"), $format)
    $synth.Speak($phrases[$name])
    $synth.Dispose()
}
Write-Output "ok : $Out"
