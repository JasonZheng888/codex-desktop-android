"""Exercise portable completed inputs and independent cache invalidation."""
import copy
import hashlib
import io
import json
import os
from pathlib import Path
import shutil
import tarfile
import tempfile
import unittest
from unittest.mock import patch

import release_components as components

release = components.release


class ComponentTests(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.addCleanup(self.temporary.cleanup)
        self.root = Path(self.temporary.name)
        self.producer = self.root / "producer"
        self.consumer = self.root / "consumer"
        self.producer.mkdir()
        self.consumer.mkdir()
        self.selected = {"version": "0.174.0", "packageLockSha256": "b" * 64}
        self.plan = {"termux": self.selected, "desktopSelector": "latest",
                     "sourceCommit": "c" * 40, "versionCode": 123, "releaseTag": "v123"}
        self.write_plan(self.producer)

    def write_plan(self, work, **updates):
        release.save(work / "plan.json", dict(copy.deepcopy(self.plan), **updates))

    def switch(self, work):
        return patch.object(release, "WORK", work)

    def transfer(self, name):
        destination = self.consumer / "components" / name
        shutil.copytree(self.producer / "components" / name, destination)
        # GitHub artifacts reset file permissions. The ELF files remain inside
        # the verified tar, so their original executable modes still survive.
        for path in destination.rglob("*"):
            path.chmod(0o755 if path.is_dir() else 0o644)
        self.write_plan(self.consumer, sourceCommit="d" * 40, versionCode=456, releaseTag="v456")
        return destination

    def mesa(self):
        archive = self.producer / "fresh-mesa.tar.gz"
        archive.write_bytes(b"a completed GPU build")
        self.write_plan(self.producer, gpuArchive=str(archive), gpuSha256=release.digest(archive))
        with self.switch(self.producer):
            components.pack("mesa", "mesa-recipe")


    def test_only_relevant_recipe_or_selected_backend_invalidates_a_component(self):
        recipes = self.root / "recipes"
        for patterns in components.RECIPES.values():
            for pattern in patterns:
                path = recipes / pattern.replace("*", "fixture")
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_text("original build recipe")
        original = components.keys(self.plan, recipes)
        (recipes / "android").mkdir()
        (recipes / "android/Activity.java").write_text("application UI update")
        (recipes / "README.md").write_text("documentation update")
        self.assertEqual(original, components.keys(dict(self.plan, sourceCommit="e" * 40), recipes))
        changed_backend = copy.deepcopy(self.plan)
        changed_backend["termux"]["packageLockSha256"] = "e" * 40
        updated = components.keys(changed_backend, recipes)
        self.assertNotEqual(original["termux"], updated["termux"])
        for name in ("mesa", "base", "native"):
            self.assertEqual(original[name], updated[name])
        (recipes / "tools/gpu/mesa-fixture.patch").write_text("updated GPU patch")
        updated = components.keys(self.plan, recipes)
        self.assertNotEqual(original["mesa"], updated["mesa"])
        self.assertEqual(original["base"], updated["base"])
        self.assertEqual(original["termux"], updated["termux"])

    def test_base_moves_between_hosts_without_the_old_bootstrap_directory(self):
        archive = self.producer / "debian-release/rootfs-original.tar.gz"
        archive.parent.mkdir()
        archive.write_bytes(b"completed pristine rootfs archive")
        (archive.parent / "debian-13-arm64-provenance.tar.gz").write_bytes(b"public provenance")
        release.save(archive.parent / "manifest.json", {"rootfs": {"sha256": release.digest(archive)}})
        self.write_plan(self.producer, baseArchive=str(archive), baseSha256=release.digest(archive),
                        baseBuildDirectory="/var/tmp/no-longer-existing-bootstrap")
        with self.switch(self.producer):
            components.pack("base", "base-recipe")
        self.transfer("base")
        shutil.rmtree(archive.parent)
        with self.switch(self.consumer):
            components.unpack("base", "base-recipe")
            value = release.state()
        self.assertTrue(Path(value["baseArchive"]).is_relative_to(self.consumer))
        self.assertEqual(Path(value["baseArchive"]).read_bytes(), b"completed pristine rootfs archive")
        self.assertNotIn("baseBuildDirectory", value)
        self.assertEqual(value["sourceCommit"], "d" * 40)
        self.assertEqual(value["versionCode"], 456)

    def test_tampered_cached_binary_is_rejected_before_import(self):
        self.mesa()
        directory = self.transfer("mesa")
        (directory / "mesa.tar.gz").write_bytes(b"tampered")
        with self.switch(self.consumer), self.assertRaisesRegex(ValueError, "completed inventory"):
            components.unpack("mesa", "mesa-recipe")

    def test_unrecorded_cached_file_is_rejected(self):
        self.mesa()
        directory = self.transfer("mesa")
        (directory / "unrecorded.txt").write_text("not an admitted release input")
        with self.switch(self.consumer), self.assertRaisesRegex(ValueError, "completed inventory"):
            components.unpack("mesa", "mesa-recipe")

    def test_cache_for_a_different_recipe_is_not_a_fallback(self):
        self.mesa()
        self.transfer("mesa")
        with self.switch(self.consumer), self.assertRaisesRegex(ValueError, "selected build inputs"):
            components.unpack("mesa", "a-different-mesa-recipe")





    def test_image_roundtrip_preserves_its_versions_but_not_the_old_apk_identity(self):
        assets = self.producer / "phone-image/assets/phone-runtime"
        assets.mkdir(parents=True)
        for name in ("release.json", "inventory.json", "codex-phone-rootfs.tar.gz"):
            (assets / name).write_text("completed image fixture")
        desktop = assets.parent / "desktop-client"
        desktop.mkdir()
        (desktop / "manifest.json").write_text("desktop fixture")
        versions = {name: "frozen-" + name for name in components.IMAGE_FIELDS}
        self.write_plan(self.producer, **versions, components={"termux": {"sha256": "f" * 64}})
        with self.switch(self.producer):
            components.pack("image", None)
        self.transfer("image")
        with self.switch(self.consumer):
            components.unpack("image")
            value = release.state()
        self.assertEqual(value["desktopVersion"], versions["desktopVersion"])
        self.assertEqual(value["versionCode"], 456)
        self.assertEqual(value["releaseTag"], "v456")
        self.assertEqual(value["components"]["termux"]["sha256"], "f" * 64)
        self.assertTrue((self.consumer / "phone-image/assets/phone-runtime/codex-phone-rootfs.tar.gz").is_file())


if __name__ == "__main__":
    unittest.main()
