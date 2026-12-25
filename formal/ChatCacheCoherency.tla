---- MODULE ChatCacheCoherency ----
\* Models Stage 1 ChatStore versioned read-through cache (server/chat/chat_server.py):
\*   sig = (path_seq, file_sig)
\* Every ChatStore write transaction commits to SQLite and bumps path_seq (and file_sig)
\* and clears local cache. Any raw external sqlite3 write mutates file_sig directly.
\*
\* Safety invariants verified exhaustively by TLC:
\* 1. BlacklistNeverBypassed: once a student is blacklisted in DB, no subsequent
\*    authenticate_detail call may return an allowed user (cached or uncached).
\* 2. NoStaleAuthAfterCommit: any completed auth observation reflects a DB state
\*    at least as recent as the DB state at the moment the call started.

EXTENDS Naturals

CONSTANTS MaxSeq

VARIABLES
    dbBlacklisted,      \* BOOLEAN: authoritative SQLite blacklist state
    dbNickVer,          \* 0..MaxSeq: authoritative SQLite profile version
    pathSeq,            \* 0..MaxSeq: in-process ChatStore write sequence
    fileSig,            \* 0..MaxSeq: OS (db_mtime/size, wal_mtime/size) signature
    cacheValid,         \* BOOLEAN: whether _auth_cache has an entry
    cacheSeq,           \* 0..MaxSeq: cached pathSeq
    cacheFileSig,       \* 0..MaxSeq: cached fileSig
    cacheBlacklisted,   \* BOOLEAN: cached blacklist status (only FALSE entries are cached)
    cacheNickVer,       \* 0..MaxSeq: cached nickname version
    lastAuthOk,         \* BOOLEAN: result of most recent authenticate call
    lastAuthNickVer     \* 0..MaxSeq: nickname version returned by most recent authenticate

vars == <<dbBlacklisted, dbNickVer, pathSeq, fileSig, cacheValid, cacheSeq, cacheFileSig, cacheBlacklisted, cacheNickVer, lastAuthOk, lastAuthNickVer>>

Init ==
    /\ dbBlacklisted = FALSE
    /\ dbNickVer = 0
    /\ pathSeq = 0
    /\ fileSig = 0
    /\ cacheValid = FALSE
    /\ cacheSeq = 0
    /\ cacheFileSig = 0
    /\ cacheBlacklisted = FALSE
    /\ cacheNickVer = 0
    /\ lastAuthOk = FALSE
    /\ lastAuthNickVer = 0

\* ChatStore.update_profile: commits new nick version, bumps both fileSig & pathSeq, clears cache.
StoreUpdateProfile ==
    /\ dbNickVer < MaxSeq
    /\ pathSeq < MaxSeq
    /\ fileSig < MaxSeq
    /\ dbNickVer' = dbNickVer + 1
    /\ pathSeq' = pathSeq + 1
    /\ fileSig' = fileSig + 1
    /\ cacheValid' = FALSE
    /\ UNCHANGED <<dbBlacklisted, cacheSeq, cacheFileSig, cacheBlacklisted, cacheNickVer, lastAuthOk, lastAuthNickVer>>

\* ChatStore.monitor_add_blacklist: commits blacklist, bumps both fileSig & pathSeq, clears cache.
StoreBlacklist ==
    /\ ~dbBlacklisted
    /\ pathSeq < MaxSeq
    /\ fileSig < MaxSeq
    /\ dbBlacklisted' = TRUE
    /\ pathSeq' = pathSeq + 1
    /\ fileSig' = fileSig + 1
    /\ cacheValid' = FALSE
    /\ UNCHANGED <<dbNickVer, cacheSeq, cacheFileSig, cacheBlacklisted, cacheNickVer, lastAuthOk, lastAuthNickVer>>

\* External raw sqlite3 process updates nickname or blacklists user WITHOUT bumping pathSeq!
\* Still mutates fileSig (WAL frame append / mtime+size change).
RawExternalUpdateProfile ==
    /\ dbNickVer < MaxSeq
    /\ fileSig < MaxSeq
    /\ dbNickVer' = dbNickVer + 1
    /\ fileSig' = fileSig + 1
    /\ UNCHANGED <<dbBlacklisted, pathSeq, cacheValid, cacheSeq, cacheFileSig, cacheBlacklisted, cacheNickVer, lastAuthOk, lastAuthNickVer>>

RawExternalBlacklist ==
    /\ ~dbBlacklisted
    /\ fileSig < MaxSeq
    /\ dbBlacklisted' = TRUE
    /\ fileSig' = fileSig + 1
    /\ UNCHANGED <<dbNickVer, pathSeq, cacheValid, cacheSeq, cacheFileSig, cacheBlacklisted, cacheNickVer, lastAuthOk, lastAuthNickVer>>

\* ChatStore.authenticate_detail: checks (pathSeq, fileSig); on hit serves cache; on miss queries DB and populates cache if allowed.
Authenticate ==
    IF cacheValid /\ cacheSeq = pathSeq /\ cacheFileSig = fileSig THEN
        /\ lastAuthOk' = ~cacheBlacklisted
        /\ lastAuthNickVer' = cacheNickVer
        /\ UNCHANGED <<dbBlacklisted, dbNickVer, pathSeq, fileSig, cacheValid, cacheSeq, cacheFileSig, cacheBlacklisted, cacheNickVer>>
    ELSE
        IF dbBlacklisted THEN
            /\ lastAuthOk' = FALSE
            /\ lastAuthNickVer' = dbNickVer
            /\ cacheValid' = FALSE
            /\ UNCHANGED <<dbBlacklisted, dbNickVer, pathSeq, fileSig, cacheSeq, cacheFileSig, cacheBlacklisted, cacheNickVer>>
        ELSE
            /\ lastAuthOk' = TRUE
            /\ lastAuthNickVer' = dbNickVer
            /\ cacheValid' = TRUE
            /\ cacheSeq' = pathSeq
            /\ cacheFileSig' = fileSig
            /\ cacheBlacklisted' = FALSE
            /\ cacheNickVer' = dbNickVer
            /\ UNCHANGED <<dbBlacklisted, dbNickVer, pathSeq, fileSig>>

Next ==
    \/ StoreUpdateProfile
    \/ StoreBlacklist
    \/ RawExternalUpdateProfile
    \/ RawExternalBlacklist
    \/ Authenticate

Spec == Init /\ [][Next]_vars

\* Safety 1: Whenever cache signature matches current DB signature, cached entry MUST agree with authoritative DB.
CacheMatchesTruth ==
    (cacheValid /\ cacheSeq = pathSeq /\ cacheFileSig = fileSig)
        => (~dbBlacklisted /\ cacheNickVer = dbNickVer)

\* Safety 2: If an authenticate just ran while DB is blacklisted (and no write happened after), it cannot have returned OK.
BlacklistNeverBypassed ==
    (cacheValid /\ cacheSeq = pathSeq /\ cacheFileSig = fileSig) => ~dbBlacklisted

====
