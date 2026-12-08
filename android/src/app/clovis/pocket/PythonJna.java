package app.clovis.pocket;

import com.sun.jna.Library;
import com.sun.jna.Native;

/**
 * Appels natifs minimaux du serveur intégré (1.69, cahier § 3.2) par JNA 5.19.1 (déjà dans l'APK pour Vosk) : aucun NDK.
 *
 * <p>Marshalling de {@code String[]} : JNA (Function.convertArgument, vérifié dans classes.jar 5.19.1) enveloppe un
 * {@code String[]} passé en argument dans un {@code StringArray}, bloc natif de {@code char*} TERMINÉ PAR NULL (un
 * pointeur de plus que d'éléments), chaque chaîne encodée en UTF-8 (encodage JNA par défaut sur Android). C'est la forme
 * attendue par {@code char **argv} ; le bloc reste vivant pendant l'appel.
 */
final class PythonJna {
    /** {@code int Py_BytesMain(int argc, char **argv)} : l'interpréteur CPython, rend le code de sortie. */
    interface PythonLib extends Library {
        int Py_BytesMain(int argc, String[] argv);
    }

    /** {@code chdir} et {@code setenv} de la libc du même ABI que libpython (indispensable sous traduction ARM64 sur émulateur x86_64). */
    interface Libc extends Library {
        int chdir(String path);
        int setenv(String name, String value, int overwrite);
    }

    private PythonJna() {
    }

    /**
     * Charge libpython3.14.so. Le chemin absolu dans {@code nativeLibraryDir} est préféré (JNA l'ouvre par dlopen dans
     * l'espace de noms de l'app) ; ses dépendances (libcrypto_python, libssl_python) se résolvent
     * par nom dans le même dossier. Peut lever UnsatisfiedLinkError : l'appelant la journalise par sa classe.
     */
    static PythonLib loadPython(String nativeLibraryDir) {
        if (nativeLibraryDir != null && !nativeLibraryDir.isEmpty()) {
            return Native.load(nativeLibraryDir + "/libpython3.14.so", PythonLib.class);
        }
        return Native.load("python3.14", PythonLib.class);
    }

    static Libc loadLibc() {
        return Native.load("c", Libc.class);
    }

    /** Arguments de l'interpréteur : {@code clovis -X utf8 -m clovis}. */
    static String[] serverArgv() {
        return new String[] {"clovis", "-X", "utf8", "-m", "clovis"};
    }
}
