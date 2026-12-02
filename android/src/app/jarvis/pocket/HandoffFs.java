package app.jarvis.pocket;

import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;

import java.io.FileDescriptor;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.file.Path;

/**
 * Implémentation Android de {@link Fs} (cahier passation § 4.5) : fichier créé par {@code Os.open} avec
 * O_CREAT | O_EXCL | O_WRONLY | O_NOFOLLOW et les droits 0600 posés dès l'ouverture (jamais par l'umask, jamais un lien
 * suivi, jamais d'écrasement), fsync du fichier et du dossier, renommage atomique qui refuse une destination existante,
 * dossiers en 0700. Aucun message d'erreur ne porte un chemin : l'IOException n'a que le nom de l'appel et le code errno.
 */
final class HandoffFs implements Fs {
    private static final int MODE_FILE = 0600;
    private static final int MODE_DIR = 0700;

    @Override
    public Out create600(Path file) throws IOException {
        int flags = OsConstants.O_CREAT | OsConstants.O_EXCL | OsConstants.O_WRONLY | OsConstants.O_NOFOLLOW
                | OsConstants.O_CLOEXEC;
        try {
            return new FdOut(Os.open(file.toString(), flags, MODE_FILE));
        } catch (ErrnoException e) {
            throw fail("create", e);
        }
    }

    @Override
    public void syncDir(Path dir) throws IOException {
        FileDescriptor fd = null;
        try {
            fd = Os.open(dir.toString(), OsConstants.O_RDONLY | OsConstants.O_CLOEXEC, 0);
            Os.fsync(fd);
        } catch (ErrnoException e) {
            throw fail("syncDir", e);
        } finally {
            closeQuietly(fd);
        }
    }

    @Override
    public void rename(Path from, Path to) throws IOException {
        if (exists(to)) {
            throw new IOException("rename : la destination existe");
        }
        try {
            Os.rename(from.toString(), to.toString());
        } catch (ErrnoException e) {
            throw fail("rename", e);
        }
    }

    @Override
    public void mkdir700(Path dir) throws IOException {
        try {
            Os.mkdir(dir.toString(), MODE_DIR);
        } catch (ErrnoException e) {
            if (e.errno != OsConstants.EEXIST) {
                throw fail("mkdir", e);
            }
        }
        try {
            Os.chmod(dir.toString(), MODE_DIR);   // l'umask a pu retirer des droits, un dossier déjà là peut en avoir trop
        } catch (ErrnoException e) {
            throw fail("chmod", e);
        }
    }

    @Override
    public void delete(Path file) throws IOException {
        try {
            Os.remove(file.toString());   // remove(3) : fichier, lien (non suivi) ou dossier vide
        } catch (ErrnoException e) {
            throw fail("delete", e);
        }
    }

    private static boolean exists(Path path) {
        try {
            Os.lstat(path.toString());
            return true;
        } catch (ErrnoException e) {
            return false;
        }
    }

    private static IOException fail(String call, ErrnoException e) {
        return new IOException(call + " : errno " + e.errno);
    }

    private static void closeQuietly(FileDescriptor fd) {
        if (fd != null) {
            try {
                Os.close(fd);
            } catch (ErrnoException e) {
                // rien de plus à faire : le descripteur est perdu pour ce processus de toute façon
            }
        }
    }

    /** Fichier ouvert : écritures complètes, fsync, fermeture unique. */
    private static final class FdOut implements Out {
        private final FileDescriptor fd;
        private boolean closed;

        FdOut(FileDescriptor fd) {
            this.fd = fd;
        }

        @Override
        public void write(byte[] b, int off, int len) throws IOException {
            if (closed || off < 0 || len < 0 || off + len > b.length) {
                throw new IOException("write : fermé ou bornes");
            }
            try {
                int done = 0;
                while (done < len) {
                    int n = Os.write(fd, b, off + done, len - done);
                    if (n <= 0) {
                        throw new IOException("write : rien écrit");
                    }
                    done += n;
                }
            } catch (ErrnoException e) {
                throw fail("write", e);
            } catch (InterruptedIOException e) {
                throw new IOException("write : interrompu");
            }
        }

        @Override
        public void sync() throws IOException {
            try {
                Os.fsync(fd);
            } catch (ErrnoException e) {
                throw fail("fsync", e);
            }
        }

        @Override
        public void close() throws IOException {
            if (closed) {
                return;
            }
            closed = true;
            try {
                Os.close(fd);
            } catch (ErrnoException e) {
                throw fail("close", e);
            }
        }
    }
}
