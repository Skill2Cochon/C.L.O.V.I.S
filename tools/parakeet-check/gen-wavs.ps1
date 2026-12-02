# Génère les WAV complémentaires du banc ParakeetCheck avec la synthèse Windows (Hortense), 16 kHz mono 16 bits.
# usage : powershell -File gen-wavs.ps1 -Out <dossier>   (les 5 WAV du banc TranscriberCheck viennent de tools/transcriber-check/gen-wavs.ps1)
param([Parameter(Mandatory = $true)][string]$Out)
Add-Type -AssemblyName System.Speech
New-Item -ItemType Directory -Force -Path $Out | Out-Null
$format = New-Object System.Speech.AudioFormat.SpeechAudioFormatInfo(16000, [System.Speech.AudioFormat.AudioBitsPerSample]::Sixteen, [System.Speech.AudioFormat.AudioChannel]::Mono)
$phrases = [ordered]@{
    'new-1-afrim'    = 'envoie un message à Afrim sur WhatsApp pour lui dire que j''arrive dans dix minutes'
    'new-2-lis'      = 'ouvre WhatsApp et lis le dernier message'
    'new-3-heure'    = 'quelle heure est-il'
    'new-4-thomas'   = 'appelle Thomas Leroy'
    'new-5-salon'    = 'mets le salon en bleu et éteins la cuisine'
}
foreach ($name in $phrases.Keys) {
    $synth = New-Object System.Speech.Synthesis.SpeechSynthesizer
    $synth.SelectVoice('Microsoft Hortense Desktop')
    $synth.SetOutputToWaveFile((Join-Path $Out "$name.wav"), $format)
    $synth.Speak($phrases[$name])
    $synth.Dispose()
}
Write-Output "ok : $Out"
