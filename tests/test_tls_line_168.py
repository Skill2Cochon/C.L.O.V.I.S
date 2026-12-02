"""1.68 : la ligne « autorités TLS » ne dit que le nombre, jamais un chemin ni un nom d'autorité."""
import re

from jarvis import lifecycle

PEM = "-----BEGIN CERTIFICATE-----\nAAAA\n-----END CERTIFICATE-----\n"


def test_no_file_is_default():
    assert lifecycle.tls_summary(None) == "défaut d'OpenSSL"


def test_three_pem_blocks(tmp_path):
    path = tmp_path / "ca.pem"
    path.write_text(PEM * 3, encoding="ascii")
    assert lifecycle.tls_summary(str(path)) == "fichier (3)"


def test_missing_empty_or_zero_blocks_never_raise(tmp_path):
    empty = tmp_path / "vide.pem"
    empty.write_text("", encoding="ascii")
    junk = tmp_path / "junk.pem"
    junk.write_text("pas un certificat", encoding="ascii")
    for target in (tmp_path / "absent.pem", empty, junk, tmp_path):   # le dossier : illisible
        assert lifecycle.tls_summary(str(target)) == "fichier illisible (0)"


def test_line_has_no_path_or_name(tmp_path):
    path = tmp_path / "nom-secret.pem"
    path.write_text(PEM * 2, encoding="ascii")
    pattern = re.compile(r"^(défaut d'OpenSSL|fichier( illisible)? \(\d+\))$")
    for value in (None, str(path), str(tmp_path / "absent")):
        line = lifecycle.tls_summary(value)
        assert pattern.match(line) and "secret" not in line and str(tmp_path) not in line


def test_only_the_first_four_megabytes_are_read(tmp_path):
    big = tmp_path / "gros.pem"
    big.write_text("x" * 4_100_000 + "-----BEGIN CERTIFICATE-----\n", encoding="ascii")
    assert lifecycle.tls_summary(str(big)) == "fichier illisible (0)"


def test_a_directory_is_unreadable(tmp_path):
    assert lifecycle.tls_summary(str(tmp_path)) == "fichier illisible (0)"
