import json
import tempfile
import unittest
from pathlib import Path

from chat_server import ChatStore, ValidationError


class AnnouncementStoreTest(unittest.TestCase):
    def setUp(self) -> None:
        self._tmp = tempfile.TemporaryDirectory()
        self.db_path = Path(self._tmp.name) / "chat.db"
        self.store = ChatStore(self.db_path)

    def tearDown(self) -> None:
        self._tmp.cleanup()

    def test_create_list_edit_toggle_and_delete(self) -> None:
        a1 = self.store.save_announcement(
            announcement_id=None,
            title="普通公告",
            content="欢迎使用吉通",
            level="info",
            pinned=False,
            active=True,
        )
        a2 = self.store.save_announcement(
            announcement_id=None,
            title="重要置顶公告",
            content="本周末系统升级",
            level="important",
            pinned=True,
            active=True,
            action_label="查看详情",
            action_url="https://example.com/notice",
        )
        active = self.store.list_active_announcements()
        self.assertEqual([a["id"] for a in active], [a2["id"], a1["id"]])
        self.assertTrue(active[0]["pinned"])
        self.assertEqual(active[0]["level"], "important")

        # Editing bumps updatedAt so Android clients re-show the updated announcement.
        edited = self.store.save_announcement(
            announcement_id=a1["id"],
            title="普通公告（修订）",
            content="欢迎使用吉通新版",
            level="info",
            pinned=False,
            active=True,
        )
        self.assertGreater(edited["updatedAt"], a1["updatedAt"])

        # Deactivating hides it from public /active while keeping it in monitor list.
        self.store.save_announcement(
            announcement_id=a2["id"],
            title=a2["title"],
            content=a2["content"],
            level=a2["level"],
            pinned=True,
            active=False,
        )
        active_after = self.store.list_active_announcements()
        self.assertEqual([a["id"] for a in active_after], [a1["id"]])
        all_items = self.store.monitor_list_announcements()
        self.assertEqual(len(all_items), 2)

        # Delete removes completely.
        self.assertTrue(self.store.delete_announcement(announcement_id=a1["id"]))
        self.assertEqual(len(self.store.list_active_announcements()), 0)
        self.assertEqual(len(self.store.monitor_list_announcements()), 1)

    def test_rejects_unsafe_url_scheme_and_empty_fields(self) -> None:
        with self.assertRaises(ValidationError):
            self.store.save_announcement(
                announcement_id=None,
                title="",
                content="正文",
            )
        with self.assertRaises(ValidationError):
            self.store.save_announcement(
                announcement_id=None,
                title="标题",
                content="正文",
                action_url="javascript:alert(1)",
            )


if __name__ == "__main__":
    unittest.main()
