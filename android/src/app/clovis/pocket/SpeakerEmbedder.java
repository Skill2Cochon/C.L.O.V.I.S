package app.clovis.pocket;

/** Calcule l'empreinte de voix (embedding) d'un extrait PCM 16 kHz mono. Rend null si le calcul est impossible. */
interface SpeakerEmbedder {
    float[] embed(short[] pcm);
}
