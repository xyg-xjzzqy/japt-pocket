----------------------------- MODULE TokenSessionWrites -----------------------------
(*
  Bounded model of ChargingRepository publishing a saved login.

  AtomicPublish = FALSE mirrors the current three independent putSecret calls:
      token -> mobile -> clear last_record.
  AtomicPublish = TRUE models publishing the same three values in one lock.

  Two writers use two different accounts and tokens.  TLC checks the safety
  invariant SessionConsistent for every reachable interleaving.
*)
EXTENDS Naturals, TLC

CONSTANTS Threads, AtomicPublish

VARIABLES token, mobile, record, pc

vars == <<token, mobile, record, pc>>

TypeOK ==
    /\ token \in {"NONE", "TA", "TB"}
    /\ mobile \in {"NONE", "A", "B"}
    /\ record \in {"NONE", "RA", "RB"}
    /\ pc \in [Threads -> {"idle", "token", "mobile", "done"}]

Owner == [t \in {"TA", "TB"} |-> IF t = "TA" THEN "A" ELSE "B"]
TokOf == [t \in Threads |-> IF t = "w1" THEN "TA" ELSE "TB"]
AccountOf == [t \in Threads |-> IF t = "w1" THEN "A" ELSE "B"]

(* Readers must never observe a new token paired with another account's mobile. *)
SessionConsistent ==
    /\ (token = "NONE") <=> (mobile = "NONE")
    /\ (token # "NONE") => (mobile = Owner[token])

Init ==
    /\ token = "NONE"
    /\ mobile = "NONE"
    /\ record = "NONE"
    /\ pc = [t \in Threads |-> "idle"]

(* Current implementation: each field is published under its own lock. *)
NonAtomicStart(t) ==
    /\ pc[t] = "idle"
    /\ token' = TokOf[t]
    /\ mobile' = mobile
    /\ record' = record
    /\ pc' = [pc EXCEPT ![t] = "token"]

NonAtomicMobile(t) ==
    /\ pc[t] = "token"
    /\ token' = token
    /\ mobile' = AccountOf[t]
    /\ record' = record
    /\ pc' = [pc EXCEPT ![t] = "mobile"]

NonAtomicFinish(t) ==
    /\ pc[t] = "mobile"
    /\ token' = token
    /\ mobile' = mobile
    /\ record' = "NONE"
    /\ pc' = [pc EXCEPT ![t] = "done"]

NonAtomicNext ==
    \E t \in Threads :
        \/ NonAtomicStart(t)
        \/ NonAtomicMobile(t)
        \/ NonAtomicFinish(t)

(* Proposed contract: token/mobile/record snapshot changes together. *)
AtomicPublishStep(t) ==
    /\ pc[t] = "idle"
    /\ token' = TokOf[t]
    /\ mobile' = AccountOf[t]
    /\ record' = "NONE"
    /\ pc' = [pc EXCEPT ![t] = "done"]

AtomicNext == \E t \in Threads : AtomicPublishStep(t)

Terminal ==
    /\ pc["w1"] = "done"
    /\ pc["w2"] = "done"
    /\ UNCHANGED vars

Next == IF AtomicPublish THEN (AtomicNext \/ Terminal) ELSE NonAtomicNext

Spec == Init /\ [][Next]_vars

=============================================================================
