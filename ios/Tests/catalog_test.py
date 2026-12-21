import unittest
from sync_catalog import KOTLIN, catalog


class SourceTest(unittest.TestCase):
    def setUp(self):
        self.source = KOTLIN.read_text(encoding='utf-8')
        self.original = catalog(self.source)

    def test_android_edit_reaches_ios(self):
        code = next(i for i in range(999, 0, -1) if i not in self.original['TYPES'])
        source = self.source.replace('Map<Int, String> = mapOf(', f'Map<Int, String> = mapOf(\n        {code} to "ТЕСТ",', 1)
        self.assertEqual('ТЕСТ', catalog(source)['TYPES'][code])

    def test_invalid_rows_abort_build(self):
        code = next(iter(self.original['TYPES']))
        for row in [f'{code} to "Duplicate",', 'unsupported(),']:
            broken = self.source.replace('Map<Int, String> = mapOf(', f'Map<Int, String> = mapOf(\n        {row}', 1)
            with self.assertRaises(ValueError):
                catalog(broken)
