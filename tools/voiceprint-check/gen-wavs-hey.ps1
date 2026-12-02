# Génère les WAV du banc « Hey Jarvis » (WakeVerifyCheck, mode wake_phrase = hey) avec la synthèse Windows, 16 kHz mono
# 16 bits. Même technique que gen-wavs.ps1 (System.Speech, voix Hortense) ; les voix françaises OneCore (Julie, Paul)
# sont ajoutées si Windows les fournit (WinRT), pour varier les timbres. Trois débits par phrase.
# Noms : <voix>__pos-<id>-<débit>.wav (doit réveiller), <voix>__neg-<id>-<débit>.wav (ne doit pas réveiller),
# <voix>__info-<id>-<débit>.wav (informatif, hors critère). Textes inventés, aucune donnée privée.
# usage : powershell -File gen-wavs-hey.ps1 -Out <dossier>
param([Parameter(Mandatory = $true)][string]$Out)
Add-Type -AssemblyName System.Speech
New-Item -ItemType Directory -Force -Path $Out | Out-Null
$format = New-Object System.Speech.AudioFormat.SpeechAudioFormatInfo(16000, [System.Speech.AudioFormat.AudioBitsPerSample]::Sixteen, [System.Speech.AudioFormat.AudioChannel]::Mono)

$phrases = [ordered]@{
    'pos-hey'          = 'Hey Jarvis'
    'pos-he'           = 'Hé Jarvis'
    'pos-hey-heure'    = 'Hey Jarvis, quelle heure est-il'
    'pos-hey-stop'     = 'Hey Jarvis, stop'
    'pos-hey-parle'    = 'Hey Jarvis, parle'
    'neg-jarvis'       = 'Jarvis'
    'neg-jarvis-heure' = 'Jarvis, quelle heure est-il'
    'neg-demande'      = "J'ai demandé à Jarvis"
    'neg-cest'         = "C'est Jarvis qui l'a fait"
    'neg-lent'         = 'Jarvis est lent'
    'neg-toi-et'       = 'Toi et Jarvis'
    'neg-elle-et'      = 'Elle et Jarvis'
    'info-eh'          = 'Eh Jarvis'
    'info-et'          = 'Et Jarvis'
}
$rates = [ordered]@{ 'lent' = '-20%'; 'normal' = '+0%'; 'rapide' = '+20%' }

function Ssml([string]$text, [string]$rate) {
    return "<speak version='1.0' xml:lang='fr-FR' xmlns='http://www.w3.org/2001/10/synthesis'><prosody rate='$rate'>$text</prosody></speak>"
}

function Save-Desktop([string]$voice, [string]$ssml, [string]$path) {
    $synth = New-Object System.Speech.Synthesis.SpeechSynthesizer
    $synth.SelectVoice($voice)
    $synth.SetOutputToWaveFile($path, $format)
    $synth.SpeakSsml($ssml)
    $synth.Dispose()
}

foreach ($id in $phrases.Keys) {
    foreach ($r in $rates.Keys) {
        Save-Desktop 'Microsoft Hortense Desktop' (Ssml $phrases[$id] $rates[$r]) (Join-Path $Out ("Hortense__{0}-{1}.wav" -f $id, $r))
    }
}

# Voix OneCore (WinRT) : sortie WAV 16 kHz mono 16 bits. Absentes ou WinRT indisponible : on s'en passe.
try {
    Add-Type -AssemblyName System.Runtime.WindowsRuntime
    [void][Windows.Media.SpeechSynthesis.SpeechSynthesizer, Windows.Media.SpeechSynthesis, ContentType = WindowsRuntime]
    [void][Windows.Storage.Streams.DataReader, Windows.Storage.Streams, ContentType = WindowsRuntime]
    $asTask = ([System.WindowsRuntimeSystemExtensions].GetMethods() | Where-Object {
            $_.Name -eq 'AsTask' -and $_.GetParameters().Count -eq 1 -and $_.GetParameters()[0].ParameterType.Name -eq 'IAsyncOperation`1' })[0]
    function Await($op, [Type]$type) {
        $task = $asTask.MakeGenericMethod($type).Invoke($null, @($op))
        $task.Wait(-1) | Out-Null
        return $task.Result
    }
    function Save-OneCore($synth, [string]$ssml, [string]$path) {
        $stream = Await ($synth.SynthesizeSsmlToStreamAsync($ssml)) ([Windows.Media.SpeechSynthesis.SpeechSynthesisStream])
        $size = [uint32]$stream.Size
        $reader = New-Object Windows.Storage.Streams.DataReader($stream.GetInputStreamAt(0))
        [void](Await ($reader.LoadAsync($size)) ([uint32]))
        $bytes = New-Object byte[] $size
        $reader.ReadBytes($bytes)
        $reader.Dispose()
        $stream.Dispose()
        [IO.File]::WriteAllBytes($path, $bytes)
    }
    # Hortense OneCore rend le même son que Hortense Desktop (mesuré : 41 WAV sur 42 identiques) : écartée.
    $oneCore = [Windows.Media.SpeechSynthesis.SpeechSynthesizer]::AllVoices | Where-Object {
        $_.Language -like 'fr*' -and $_.DisplayName -ne 'Microsoft Hortense' }
    foreach ($v in $oneCore) {
        $label = ($v.DisplayName -replace '^Microsoft ', '') + 'OC'
        $synth = New-Object Windows.Media.SpeechSynthesis.SpeechSynthesizer
        $synth.Voice = $v
        foreach ($id in $phrases.Keys) {
            foreach ($r in $rates.Keys) {
                Save-OneCore $synth (Ssml $phrases[$id] $rates[$r]) (Join-Path $Out ("{0}__{1}-{2}.wav" -f $label, $id, $r))
            }
        }
        $synth.Dispose()
    }
} catch {
    Write-Output ("voix OneCore indisponibles : " + $_.Exception.GetType().Name)
}
Write-Output "ok : $Out"
