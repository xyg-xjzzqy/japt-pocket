"""Deterministic-seed property-based tests for server/chat/chat_server.py.

Covers:
1. Input validator & SQL LIKE escaping properties across fuzzed Unicode/control strings.
2. Blacklist supremacy & no-auto-restore invariant (including Stage 1 auth cache invalidation).
3. Auth & message-window cache coherency under randomized writes + raw external sqlite3 mutations.
4. Message revision monotonicity, clientId idempotency, and resetEpoch non-decrease.
5. LoginThrottle peer isolation, window enforcement, and reset on success.

Replay any failing seed via: JAPT_PY_PROPERTY_SEED=<seed> python -m unittest test_chat_properties.py
"""

from __future__ import annotations

import os
import pathlib
import random
import sqlite3
import tempfile
import unittest

import chat_server as cs


def _property_seed() -> int:
    raw = os.environ.get("JAPT_PY_PROPERTY_SEED", "").strip()
    if raw:
        return int(raw)
    return random.SystemRandom().randint(1, 2**63 - 1)


def _rand_str(rng: random.Random, alphabet: str, lo: int, hi: int) -> str:
    return "".join(rng.choice(alphabet) for _ in range(rng.randint(lo, hi)))


class ChatServerPropertiesTest(unittest.TestCase):
    def setUp(self) -> None:
        self.seed = _property_seed()
        self.rng = random.Random(self.seed)

    def _fail_with_seed(self, msg: str) -> None:
        self.fail(f"[seed={self.seed}] {msg}")

    def test_validators_reject_control_chars_and_preserve_canonical_idempotence(self) -> None:
        alphabet = "abcXYZ0129_- 测试\n\r\t\x00\x07\u200b%_\\"
        for _ in range(250):
            s = _rand_str(self.rng, alphabet, 0, 80)

            nick = cs.validate_nickname(s)
            if nick is not None:
                if not (1 <= len(nick) <= cs.MAX_NICKNAME_CHARS):
                    self._fail_with_seed(f"nickname bounds violated: {nick!r}")
                self.assertEqual(cs.validate_nickname(nick), nick)

            msg = cs.validate_message(s)
            if msg is not None:
                if not (1 <= len(msg) <= cs.MAX_MESSAGE_CHARS):
                    self._fail_with_seed(f"message bounds violated: {msg!r}")
                self.assertEqual(cs.validate_message(msg), msg)

            escaped = cs.escape_like(s)
            # Every raw % or _ must be preceded by an odd number of backslashes.
            i = 0
            while i < len(escaped):
                if escaped[i] == "\\":
                    i += 2
                    continue
                if escaped[i] in ("%", "_"):
                    self._fail_with_seed(f"unescaped wildcard in {escaped!r} from {s!r}")
                i += 1

    def test_blacklist_supremacy_and_no_auto_restore_property(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            store = cs.ChatStore(pathlib.Path(tmp) / "bl_prop.db")
            for i in range(40):
                sid = f"2026{1000 + i}"
                dev = f"device_prop_{i:04d}_abcd"
                app, _, _ = store.apply_chat(sid, dev)
                store.monitor_review_application(app["id"], "approve", "", "admin")
                token, _, user = store.enter_chat(sid, dev)

                # Prime Stage 1 auth cache with repeated reads.
                self.assertIsNotNone(store.authenticate(token))
                self.assertIsNotNone(store.authenticate(token))

                # Blacklist MUST immediately revoke cached and live sessions.
                store.monitor_add_blacklist(sid, f"violation-{i}", "admin")
                authed, reason = store.authenticate_detail(token)
                self.assertIsNone(authed, f"[seed={self.seed}] blacklisted token must fail")
                self.assertIn(reason, ("invalid", "blacklisted"))

                with self.assertRaises(cs.ChatAccessError):
                    store.enter_chat(sid, dev)
                with self.assertRaises(cs.ChatAccessError):
                    store.apply_chat(sid, dev)

                # Removing from blacklist must NEVER automatically restore old tokens or access.
                store.monitor_remove_blacklist(sid, "admin")
                authed2, _ = store.authenticate_detail(token)
                self.assertIsNone(authed2, f"[seed={self.seed}] removed blacklist must not revive old token")
                with self.assertRaises(cs.ChatAccessError):
                    store.enter_chat(sid, dev)

    def test_stage1_cache_coherency_under_random_ops_and_raw_sqlite_mutations(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            db_path = pathlib.Path(tmp) / "cache_prop.db"
            store = cs.ChatStore(db_path)

            users = []
            for idx in range(3):
                sid = f"2025{2000 + idx}"
                dev = f"device_cache_{idx:04d}_xyz"
                app, _, _ = store.apply_chat(sid, dev)
                store.monitor_review_application(app["id"], "approve", "", "admin")
                token, _, user = store.enter_chat(sid, dev)
                users.append((sid, dev, token, user["id"]))

            last_rev = 0
            last_epoch = 0
            for step in range(80):
                op = self.rng.choice(["send", "dup_send", "recall", "poll", "poll_all", "profile", "mute", "raw_sql", "clear"])
                sid, dev, token, uid = self.rng.choice(users)

                if op == "send":
                    cid = f"cid_{step:04d}_abcdef"
                    try:
                        m = store.send_message(uid, cid, f"msg-{step}")
                        self.assertGreater(m["revision"], last_rev)
                        last_rev = m["revision"]
                    except cs.UserMutedError:
                        pass
                elif op == "dup_send":
                    cid = f"cid_idem_{step % 5:04d}_aa"
                    try:
                        m1 = store.send_message(uid, cid, "same-text")
                        m2 = store.send_message(uid, cid, "different-ignored")
                        self.assertEqual(m1["id"], m2["id"])
                        self.assertEqual(m1["revision"], m2["revision"])
                        last_rev = max(last_rev, m1["revision"])
                    except cs.UserMutedError:
                        pass
                elif op == "recall":
                    msgs, _ = store.list_messages_with_epoch(None, 50)
                    own = [m for m in msgs if m["senderId"] == uid and m["recalledAt"] is None]
                    if own:
                        target = self.rng.choice(own)
                        recalled = store.recall_message(uid, target["id"])
                        self.assertGreater(recalled["revision"], last_rev)
                        last_rev = recalled["revision"]
                elif op == "profile":
                    store.update_profile(uid, nickname=f"昵称{step}")
                    authed = store.authenticate(token)
                    self.assertIsNotNone(authed)
                    self.assertEqual(authed["nickname"], f"昵称{step}")
                elif op == "mute":
                    if self.rng.random() < 0.5:
                        store.monitor_mute_user(uid, 5)
                    else:
                        store.monitor_unmute_user(uid)
                elif op == "raw_sql":
                    # External raw sqlite3 mutation bypassing ChatStore MUST invalidate Stage 1 caches!
                    new_nick = f"Raw{step}"
                    conn = sqlite3.connect(str(db_path))
                    try:
                        conn.execute("UPDATE users SET nickname = ? WHERE id = ?", (new_nick, uid))
                        conn.commit()
                    finally:
                        conn.close()
                    authed = store.authenticate(token)
                    self.assertIsNotNone(authed)
                    self.assertEqual(
                        authed["nickname"],
                        new_nick,
                        f"[seed={self.seed}] stale auth cache after raw sqlite UPDATE at step {step}",
                    )
                elif op == "clear" and step % 25 == 0:
                    epoch, _ = store.monitor_clear_messages()
                    self.assertGreater(epoch, last_epoch)
                    last_epoch = epoch
                    msgs, ep = store.list_messages_with_epoch(None, 50)
                    self.assertEqual(msgs, [])
                    self.assertEqual(ep, last_epoch)
                else:
                    # Compare cached list_messages_with_epoch against a fresh ground-truth ChatStore instance.
                    after = None if op == "poll_all" else self.rng.choice([0, max(0, last_rev - 2), last_rev, last_rev + 5])
                    limit = self.rng.choice([1, 5, 20, 60])
                    actual_msgs, actual_ep = store.list_messages_with_epoch(after, limit)
                    # Second call hits memory cache directly.
                    cached_msgs, cached_ep = store.list_messages_with_epoch(after, limit)
                    self.assertEqual(actual_msgs, cached_msgs)
                    self.assertEqual(actual_ep, cached_ep)

                    truth = cs.ChatStore(db_path)
                    expected_msgs, expected_ep = truth.list_messages_with_epoch(after, limit)
                    self.assertEqual(
                        actual_msgs,
                        expected_msgs,
                        f"[seed={self.seed}] message cache mismatch at step {step} after={after} limit={limit}",
                    )
                    self.assertEqual(actual_ep, expected_ep)

    def test_login_throttle_peer_isolation_and_reset_property(self) -> None:
        for _ in range(100):
            limit = self.rng.randint(1, 10)
            throttle = cs.LoginThrottle(max_failures=limit, window_seconds=300)
            peer_a = f"10.0.0.{self.rng.randint(1, 120)}"
            peer_b = f"10.0.1.{self.rng.randint(1, 120)}"
            for _ in range(limit):
                self.assertTrue(throttle.allow(peer_a))
                throttle.record_failure(peer_a)
            self.assertFalse(throttle.allow(peer_a))
            self.assertTrue(throttle.allow(peer_b))
            throttle.record_success(peer_a)
            self.assertTrue(throttle.allow(peer_a))


if __name__ == "__main__":
    unittest.main()
