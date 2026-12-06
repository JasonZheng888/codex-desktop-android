"""Read the single source of Android release versions."""
from pathlib import Path
import re


def read(path):
    values = {}
    for line in Path(path).read_text(encoding='utf-8').splitlines():
        line = line.strip()
        if not line or line.startswith('#'):
            continue
        key, value = line.split('=', 1)
        if key in values or not re.fullmatch(r'0|[1-9][0-9]*', value):
            raise ValueError('Invalid or duplicate release version component')
        values[key] = int(value)
    if set(values) != {'major', 'minor', 'patch', 'build', 'versionCode'}:
        raise ValueError('Incomplete release version')
    if not 1 <= values['versionCode'] <= 2100000000 or values['build'] < 1:
        raise ValueError('Invalid Android versionCode/build')
    return {**values, 'versionName': '.'.join(str(values[key]) for key in ('major','minor','patch','build'))}
