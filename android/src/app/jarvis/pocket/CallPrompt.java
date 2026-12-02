package app.jarvis.pocket;

/**
 * Machine à états de la pastille d'appel, du rond et du contour (1.36, lot 4). Pure, immuable : une décision par
 * observation ({@link #observe}) ou par appui ({@link #press}). Elle ne touche à rien : elle dit seulement quoi montrer
 * ({@link Show}) et quoi demander ({@link Act}).
 *
 * <p>Règle d'entrée : une écoute d'appel ne démarre que par « Transcrire » (START_PROMPT), ou seule quand « Activer par
 * défaut » est cochée (START_AUTO), et jamais avant que l'appel soit décroché (mode d'appel). La notification de repli
 * « J'ai prévenu, écouter » est l'autre entrée (OFFER_NOTIFICATION, sur la fenêtre refusée). Réglage éteint = rien du
 * tout. Un appel déjà actif à la première observation est DONE : jamais de pastille ni de démarrage au milieu d'un appel.
 */
final class CallPrompt {
    enum St { NONE, ASKING, ARMED, AUTO_WAIT, STARTING, HELD, DONE, ENDED_WAIT }

    enum Show { NONE, PILL, PILL_OK, DOT, RING }

    enum Act { NONE, START_PROMPT, START_AUTO, OFFER_NOTIFICATION, CANCEL_OFFER, REFRESH }

    /** État de l'écoute, vu par le pilote. */
    enum Listen { IDLE, CLOSING, CALL, OTHER }

    /** Issue du dernier ordre de démarrage. */
    enum Start { NONE, RETRY, OK, REFUSED }

    enum Button { TRANSCRIBE, NO }

    /** Une observation (valeurs seulement : aucun texte, aucun nom). Remplie par le sondage, relue une fois. */
    static final class Obs {
        long nowMs;
        int mode;
        boolean noticePresent;
        /** Le paquet de l'appel est dans les applis choisies. */
        boolean listed;
        /** Un avis d'appel de ce paquet avec écran plein, publié il y a moins de RING_FRESH_MS. */
        boolean ringFresh;
        boolean enabled;
        boolean auto;
        boolean a11y;
        /** Écran verrouillé : sans effet sur la décision (les textes sont fixes). */
        boolean locked;
        Listen listen = Listen.IDLE;
        Start start = Start.NONE;
        /** Les réglages ont été relus (ou 1 s a passé) depuis le début de l'appel. */
        boolean refreshDone = true;
        /** L'accessibilité est reliée mais l'ajout de la fenêtre a été refusé. */
        boolean windowRefused;
        long recChangedMs;
        boolean silenced;
    }

    static final class Decision {
        final CallPrompt next;
        final Show show;
        final Act act;

        Decision(CallPrompt next, Show show, Act act) {
            this.next = next;
            this.show = show;
            this.act = act;
        }
    }

    private static final class F implements Cloneable {
        St st = St.NONE;
        boolean seen;
        boolean sawNone;
        boolean awaitRefresh;
        boolean answered;
        boolean offerPending;
        boolean offerSent;
        /** Un ordre de démarrage a été donné pour cet appel (le serveur peut répondre après la garde de 12 s). */
        boolean startGiven;
        long answeredAt;
        long okSince;
        long noCallSince;
        long callSince;
        long heldSince;
        long startingSince;
        long lastTry;
        Act startAct = Act.NONE;

        F copy() {
            try {
                return (F) clone();
            } catch (CloneNotSupportedException e) {
                throw new IllegalStateException(e);
            }
        }
    }

    private final F f;

    private CallPrompt(F f) {
        this.f = f;
    }

    static CallPrompt start() {
        return new CallPrompt(new F());
    }

    St state() {
        return f.st;
    }

    static boolean isCall(int mode) {
        return mode == 2 || mode == 3;
    }

    static boolean isScreening(int mode) {
        return mode >= 4 && mode <= 6;
    }

    // ------------------------------------------------------------------ observation

    Decision observe(Obs o) {
        if (!o.enabled) {
            return new Decision(start(), Show.NONE, Act.NONE);   // réglage éteint : tout retiré, la suite repart de zéro
        }
        F n = f.copy();
        Act act = Act.NONE;
        boolean active = isCall(o.mode);
        boolean screen = isScreening(o.mode);
        boolean ringing = o.listed && (o.mode == 1 || (o.mode == 0 && o.ringFresh));
        if (!n.seen) {
            n.seen = true;
            if (active || screen) {
                n.st = St.DONE;
            }
        }
        if (active || ringing || screen) {
            n.noCallSince = 0;
        } else if (n.noCallSince == 0) {
            n.noCallSince = o.nowMs;
        }
        boolean ended = n.noCallSince != 0 && o.nowMs - n.noCallSince >= ListenTuning.CALL_END_GRACE_MS;
        if ((n.st == St.ASKING || n.st == St.AUTO_WAIT) && n.awaitRefresh && o.refreshDone) {
            n.awaitRefresh = false;                       // la relecture arrive : la case cochée ou non décide
            n.st = o.auto ? St.AUTO_WAIT : St.ASKING;
        }
        switch (n.st) {
            case NONE:
                act = none(n, o, ringing, active, screen);
                break;
            case ASKING:
                act = asking(n, o, active, screen, ended);
                break;
            case AUTO_WAIT:
            case ARMED:
                act = waiting(n, o, active, screen, ended);
                break;
            case STARTING:
                act = starting(n, o, active, screen);
                break;
            case HELD:
                if (o.listen != Listen.CALL) {
                    n.st = St.DONE;
                    n.startGiven = false;                 // l'écoute est finie : pas de reprise
                }
                break;
            case DONE:
                act = done(n, o, active, ended);
                break;
            default:
                if (!o.noticePresent && !active) {
                    CallPrompt fresh = start();
                    fresh.f.seen = true;
                    fresh.f.sawNone = true;
                    return new Decision(fresh, Show.NONE, Act.NONE);
                }
                break;
        }
        CallPrompt next = new CallPrompt(n);
        return new Decision(next, next.show(o), act);
    }

    private Act none(F n, Obs o, boolean ringing, boolean active, boolean screen) {
        if (screen) {
            n.st = St.DONE;
            return Act.NONE;
        }
        if (o.mode == 0 && !ringing) {
            n.sawNone = true;
            n.callSince = 0;
            return Act.NONE;
        }
        if (ringing) {
            return begin(n, o, false);
        }
        if (!active) {
            return Act.NONE;
        }
        if (!n.sawNone) {
            n.st = St.DONE;                               // un appel déjà en route : jamais de proposition au milieu
            return Act.NONE;
        }
        if (n.callSince == 0) {
            n.callSince = o.nowMs;
        }
        if (o.listed) {
            return begin(n, o, true);                     // appel sortant : même pastille, même délai de 30 s
        }
        if (o.nowMs - n.callSince > ListenTuning.PROMPT_AFTER_ANSWER_MS) {
            n.st = St.DONE;                               // le paquet n'est jamais venu : rien n'est proposé
        }
        return Act.NONE;
    }

    private Act begin(F n, Obs o, boolean outgoing) {
        if (!o.a11y) {
            n.st = St.DONE;                               // sans accessibilité Android rend du silence : rien
            return Act.NONE;
        }
        n.st = o.auto ? St.AUTO_WAIT : St.ASKING;
        n.awaitRefresh = true;
        if (outgoing) {
            n.answered = true;
            n.answeredAt = o.nowMs;
        }
        return Act.REFRESH;
    }

    private Act asking(F n, Obs o, boolean active, boolean screen, boolean ended) {
        if (screen || !o.a11y) {
            n.st = St.DONE;
            return Act.NONE;
        }
        if (o.windowRefused) {
            n.st = St.DONE;                               // fenêtre impossible : repli sur la notification, dès l'appel
            n.offerPending = true;
            return done(n, o, active, false);
        }
        if (active && !n.answered) {
            n.answered = true;
            n.answeredAt = o.nowMs;
        }
        if (n.answered && o.nowMs - n.answeredAt > ListenTuning.PROMPT_AFTER_ANSWER_MS) {
            n.st = St.DONE;                               // décroché sans réponse : rien n'est écouté ni reproposé
        } else if (ended) {
            n.st = St.ENDED_WAIT;
        }
        return Act.NONE;
    }

    private Act waiting(F n, Obs o, boolean active, boolean screen, boolean ended) {
        if (screen || !o.a11y) {
            n.st = St.DONE;
        } else if (o.windowRefused && n.st == St.AUTO_WAIT) {
            n.st = St.DONE;                               // pas de signal visible possible : jamais d'écoute seule, repli
            n.offerPending = true;                        // sur la notification « J'ai prévenu, écouter » au décroché
            return done(n, o, active, false);
        } else if (n.awaitRefresh) {
            return Act.NONE;                              // la case « Activer par défaut » n'est pas encore relue
        } else if (active) {
            boolean auto = n.st == St.AUTO_WAIT;
            n.st = St.STARTING;
            n.startingSince = o.nowMs;
            n.lastTry = o.nowMs;
            n.startAct = auto ? Act.START_AUTO : Act.START_PROMPT;
            n.startGiven = true;
            return n.startAct;
        } else if (ended) {
            n.st = St.ENDED_WAIT;
        }
        return Act.NONE;
    }

    private Act starting(F n, Obs o, boolean active, boolean screen) {
        long now = o.nowMs;
        if (screen) {
            n.st = St.DONE;
            n.startGiven = false;
        } else if (o.start == Start.OK || o.listen == Listen.CALL) {
            n.st = St.HELD;
            n.heldSince = now;
        } else if (o.start == Start.REFUSED) {
            n.st = St.DONE;                               // refus (micro occupé, sonde, « deja ») : journal seul
            n.startGiven = false;
        } else if (now - n.startingSince > ListenTuning.START_GUARD_MS) {
            n.st = St.DONE;                               // pilote muet : DONE, mais si l'écoute d'appel finit par tenir
                                                          // le micro (serveur lent), done() repasse en HELD (contour)
        } else if (!active) {
            n.st = St.ENDED_WAIT;
        } else if (o.start == Start.RETRY) {              // écoute de pièce en fermeture : nouvel essai, 5 s au plus
            if (now - n.startingSince >= ListenTuning.START_RETRY_MAX_MS) {
                n.st = St.DONE;
            } else if (now - n.lastTry >= ListenTuning.START_RETRY_MS) {
                n.lastTry = now;
                return n.startAct;
            }
        }
        return Act.NONE;
    }

    private Act done(F n, Obs o, boolean active, boolean ended) {
        if (n.startGiven && o.listen == Listen.CALL) {
            n.st = St.HELD;                               // serveur lent : l'appel est bien transcrit, le signal doit suivre
            n.heldSince = o.nowMs;
            return Act.NONE;
        }
        if (n.offerPending && active) {
            n.offerPending = false;
            n.offerSent = true;
            return Act.OFFER_NOTIFICATION;
        }
        if (ended) {
            n.st = St.ENDED_WAIT;
            if (n.offerSent) {
                n.offerSent = false;
                return Act.CANCEL_OFFER;
            }
        }
        return Act.NONE;
    }

    private Show show(Obs o) {
        if (!o.a11y) {
            return Show.NONE;
        }
        switch (f.st) {
            case ASKING:
                return Show.PILL;
            case AUTO_WAIT:
            case STARTING:
                return Show.DOT;
            case ARMED:
                return o.nowMs - f.okSince < ListenTuning.PILL_OK_MS ? Show.PILL_OK : Show.DOT;
            case HELD:
                if (o.silenced) {
                    return Show.NONE;                      // Jarvis rendu muet : pas d'anneau
                }
                long since = Math.max(f.heldSince, o.recChangedMs);
                return o.nowMs - since >= ListenTuning.MIC_CHIP_MS ? Show.RING : Show.DOT;
            default:
                return Show.NONE;
        }
    }

    // ------------------------------------------------------------------ appui

    /** « Transcrire », « Non » ou glissement vers le haut (= Non). Sans effet hors de la pastille. */
    Decision press(Button button, int audioMode, long nowMs) {
        if (f.st != St.ASKING) {
            return new Decision(this, Show.NONE, Act.NONE);
        }
        F n = f.copy();
        n.awaitRefresh = false;
        if (button == Button.NO) {
            n.st = St.DONE;
            return new Decision(new CallPrompt(n), Show.NONE, Act.NONE);
        }
        if (isCall(audioMode)) {
            n.st = St.STARTING;
            n.startingSince = nowMs;
            n.lastTry = nowMs;
            n.startAct = Act.START_PROMPT;
            n.startGiven = true;
            return new Decision(new CallPrompt(n), Show.DOT, Act.START_PROMPT);
        }
        n.st = St.ARMED;
        n.okSince = nowMs;
        return new Decision(new CallPrompt(n), Show.PILL_OK, Act.NONE);   // rien n'est écouté avant le décroché
    }
}
