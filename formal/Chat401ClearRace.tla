---- MODULE Chat401ClearRace ----
\* Models RT-06: an in-flight chat request holding stale token T1 observes HTTP 401
\* concurrently with a fresh login installing token T2.
\*
\* Broken (AtomicCAS = FALSE): check-then-clear without mutual exclusion lets the
\* stale 401 handler pass `chatToken == T1`, pause while login writes `T2`, and
\* then clear T2 and disable chat.
\*
\* Fixed (AtomicCAS = TRUE): models ChatRepository.invalidateIfCurrent holding
\* sessionMutex + localStateLock across check, clearChatSession, and setChatEnabled(FALSE).

CONSTANTS AtomicCAS

VARIABLES
    chatToken,      \* "NONE" | "T1" | "T2"
    chatEnabled,    \* BOOLEAN
    pc401,          \* "idle" | "checked" | "done"
    pcLogin         \* "idle" | "done"

vars == <<chatToken, chatEnabled, pc401, pcLogin>>

Init ==
    /\ chatToken = "T1"
    /\ chatEnabled = TRUE
    /\ pc401 = "idle"
    /\ pcLogin = "idle"

\* Non-atomic (broken) 401 check step: observes T1 without holding lock until clear.
Broken401Check ==
    /\ ~AtomicCAS
    /\ pc401 = "idle"
    /\ chatToken = "T1"
    /\ pc401' = "checked"
    /\ UNCHANGED <<chatToken, chatEnabled, pcLogin>>

\* Non-atomic (broken) 401 check observes token already changed and skips clear.
Broken401Skip ==
    /\ ~AtomicCAS
    /\ pc401 = "idle"
    /\ chatToken # "T1"
    /\ pc401' = "done"
    /\ UNCHANGED <<chatToken, chatEnabled, pcLogin>>

\* Non-atomic (broken) 401 clear step: unconditionally clears whatever token is installed now.
Broken401Clear ==
    /\ ~AtomicCAS
    /\ pc401 = "checked"
    /\ chatToken' = "NONE"
    /\ chatEnabled' = FALSE
    /\ pc401' = "done"
    /\ UNCHANGED pcLogin

\* Atomic (fixed) invalidateIfCurrent(T1): check + clear + disable in one serialized critical section.
Atomic401Invalidate ==
    /\ AtomicCAS
    /\ pc401 = "idle"
    /\ IF chatToken = "T1" THEN
           /\ chatToken' = "NONE"
           /\ chatEnabled' = FALSE
       ELSE
           /\ UNCHANGED <<chatToken, chatEnabled>>
    /\ pc401' = "done"
    /\ UNCHANGED pcLogin

\* Fresh user login installs T2 and enables chat atomically under the same sessionMutex.
LoginInstallT2 ==
    /\ pcLogin = "idle"
    /\ chatToken' = "T2"
    /\ chatEnabled' = TRUE
    /\ pcLogin' = "done"
    /\ UNCHANGED pc401

Terminated ==
    /\ pc401 = "done"
    /\ pcLogin = "done"
    /\ UNCHANGED vars

Next ==
    \/ Broken401Check
    \/ Broken401Skip
    \/ Broken401Clear
    \/ Atomic401Invalidate
    \/ LoginInstallT2
    \/ Terminated

Spec == Init /\ [][Next]_vars

\* Safety invariant: once fresh login T2 has committed, stale T1's 401 MUST NEVER wipe T2 or disable chat.
ActiveSessionPreserved ==
    (pcLogin = "done") => (chatToken = "T2" /\ chatEnabled = TRUE)

\* Session consistency: chatEnabled agrees with presence of a non-NONE token.
TokenEnabledConsistent ==
    chatEnabled <=> (chatToken # "NONE")

====
