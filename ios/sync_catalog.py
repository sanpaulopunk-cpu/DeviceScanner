"""Generate the client catalogue from the literal tables in Android DeviceTypes.kt."""
import json
import re
from pathlib import Path

MAIN = Path(__file__).resolve().parents[1] / 'app/src/main'
KOTLIN = MAIN / 'java/com/example/devicescanner/data/DeviceTypes.kt'


def block(source, declaration):
    matches = re.findall(r'(?m)^\s*' + declaration + r'\s*\(\s*\n([\s\S]*?)^\s*\)\s*$', source)
    if len(matches) != 1:
        raise ValueError(f'Expected one complete declaration: {declaration}')
    return [line.strip() for line in matches[0].splitlines() if line.strip()]


def entries(source, name, value_type):
    rows = block(source, rf'private val {name}:\s*Map<Int,\s*{value_type}>\s*=\s*mapOf')
    result = {}
    literal = r'"[^"\\$]+"' if value_type == 'String' else r'[0-9]+'
    for row in rows:
        match = re.fullmatch(r'([0-9]+)\s+to\s+(' + literal + r')\s*,?', row)
        if not match:
            raise ValueError(f'Unsupported entry in {name}: {row}')
        key = int(match[1])
        if key in result or key > 999:
            raise ValueError(f'Duplicate or invalid model in {name}: {key}')
        result[key] = json.loads(match[2])
    if not result:
        raise ValueError(f'Empty catalogue: {name}')
    return result


def catalog(source):
    source = re.sub(r'//[^\n]*', '', source)
    names = entries(source, 'CODE_TO_TYPE', 'String')
    local = entries(source, 'DEV_TYPE_BY_CODE', 'Int')
    if not local.keys() <= names.keys():
        raise ValueError('Unidentified model in DEV_TYPE_BY_CODE')
    amr = source.split('val AMR4: DeviceType = DeviceType(', 1)[1].split('\n    )', 1)[0]
    parts = []
    for line in block(amr, r'subDevices\s*=\s*listOf'):
        m = re.fullmatch(r'SubDevice\("([^"\\$]+)",\s*([0-9]+),\s*(required\s*=\s*true,\s*)?devType\s*=\s*([0-9]+)\),?', line)
        if not m or int(m[2]) != len(parts) or bool(m[3]) != (not parts):
            raise ValueError(f'Unsupported AMR4 entry: {line}')
        parts.append([m[1], int(m[2]), int(m[4])])
    if len(parts) != 10 or not re.search(r'\bslotCount\s*=\s*10,', amr):
        raise ValueError('AMR4 slot layout changed. Review iOS component handling.')
    return {'TYPES': names, 'LOCAL_CODES': local, 'AMR': parts}


def generate(target):
    data = catalog(KOTLIN.read_text(encoding='utf-8'))
    script = ''.join(f'const {key} = {json.dumps(value, ensure_ascii=False, indent=2)};\n'
                     for key, value in data.items())
    if '</script' in script.lower():
        raise ValueError('Invalid model name')
    target.write_text(script, encoding='utf-8')
    print(', '.join(f'{name} = {len(rows)}' for name, rows in data.items()))
