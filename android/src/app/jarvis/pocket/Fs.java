package app.jarvis.pocket;

import java.io.Closeable;
import java.io.IOException;
import java.nio.file.Path;

/**
 * Gestes système de la passation (java pur) : créer un fichier en 600 dès l'ouverture, fsync du fichier et du dossier,
 * renommer, droits 700, effacer. {@link HandoffStore} n'en connaît pas d'autres : java.nio pour les bancs
 * (check/.../HandoffKit.java), l'implémentation Android au lot suivant. Chaque méthode peut lever une IOException ;
 * aucune ne remplace un fichier existant.
 */
interface Fs {
    /** Fichier ouvert en écriture. */
    interface Out extends Closeable {
        void write(byte[] b, int off, int len) throws IOException;

        /** fsync du fichier. */
        void sync() throws IOException;

        @Override
        void close() throws IOException;
    }

    /** Crée un NOUVEAU fichier, droits 600 posés dès l'ouverture (jamais par l'umask) ; échoue s'il existe. */
    Out create600(Path file) throws IOException;

    /** fsync du dossier (rend durables les créations, effacements et renommages qu'il contient). */
    void syncDir(Path dir) throws IOException;

    /** Renommage atomique ; échoue si la destination existe. */
    void rename(Path from, Path to) throws IOException;

    /** Crée le dossier s'il manque (sans ses parents), puis droits 700 ; sans erreur s'il existe déjà. */
    void mkdir700(Path dir) throws IOException;

    /** Efface un fichier, un lien (sans le suivre) ou un dossier vide. */
    void delete(Path file) throws IOException;
}
