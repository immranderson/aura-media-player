"""Install or handle Aura Share's folder Quick Action for Finder."""

import argparse
from pathlib import Path
import plistlib
import shlex
import subprocess
import tempfile
import uuid

from share_control import resolve_folder, switch_running_share
from share_state import DEFAULT_DIRECTORY


NAME = 'Share with Aura'
BUNDLE_ID = 'com.tomdroid.aurashare.finder'
SHELL_ACTION = Path('/System/Library/Automator/Run Shell Script.action')
PBS = '/System/Library/CoreServices/pbs'


def install(services, launcher):
    workflow = services / f'{NAME}.workflow'
    contents = workflow / 'Contents'
    contents.mkdir(parents=True, exist_ok=True)
    info_file = contents / 'Info.plist'
    if info_file.exists() and plistlib.loads(info_file.read_bytes()).get('CFBundleIdentifier') != BUNDLE_ID:
        raise ValueError(f'A Finder action named {NAME} already exists.')
    info = {
        'CFBundleDevelopmentRegion': 'en',
        'CFBundleIdentifier': BUNDLE_ID,
        'CFBundleName': NAME,
        'CFBundleShortVersionString': '1.0',
        'NSServices': [{
            'NSMenuItem': {'default': NAME},
            'NSMessage': 'runWorkflowAsService',
            'NSRequiredContext': {'NSApplicationIdentifier': 'com.apple.finder'},
            'NSSendFileTypes': ['public.folder'],
        }],
    }
    shell_info = plistlib.loads((SHELL_ACTION / 'Contents' / 'Info.plist').read_bytes())
    parameters = dict(shell_info['AMDefaultParameters'],
                      COMMAND_STRING=f'exec /usr/bin/python3 {shlex.quote(str(launcher))} "$@"',
                      CheckedForUserDefaultShell=True, inputMethod=1, shell='/bin/sh')
    action = {
        'ActionName': shell_info['AMName'],
        'ActionBundlePath': str(SHELL_ACTION),
        'BundleIdentifier': shell_info['CFBundleIdentifier'],
        'CFBundleVersion': shell_info['CFBundleVersion'],
        'Class Name': shell_info['NSPrincipalClass'],
        'AMAccepts': shell_info['AMAccepts'],
        'AMProvides': shell_info['AMProvides'],
        'ActionParameters': parameters,
        'UUID': str(uuid.uuid4()).upper(),
        'InputUUID': str(uuid.uuid4()).upper(),
        'OutputUUID': str(uuid.uuid4()).upper(),
    }
    document = {
        'AMDocumentVersion': '2',
        'actions': [{'action': action, 'isViewVisible': True}],
        'connectors': {},
        'workflowMetaData': {
            'serviceApplicationBundleID': 'com.apple.finder',
            'serviceApplicationPath': '/System/Library/CoreServices/Finder.app',
            'serviceInputTypeIdentifier': 'com.apple.Automator.fileSystemObject.folder',
            'serviceOutputTypeIdentifier': 'com.apple.Automator.nothing',
            'serviceProcessesInput': False,
            'workflowTypeIdentifier': 'com.apple.Automator.servicesMenu',
        },
    }
    (contents / 'document.wflow').write_bytes(plistlib.dumps(document))
    info_file.write_bytes(plistlib.dumps(info))
    return workflow


def start_share(folder):
    if switch_running_share(DEFAULT_DIRECTORY, folder):
        return
    launcher = Path(__file__).with_name('Start Aura Share.command').resolve()
    with tempfile.NamedTemporaryFile(mode='w', encoding='utf-8', prefix='Aura Share ', suffix='.command', delete=False) as script:
        temporary = Path(script.name)
        script.write('#!/bin/sh\n/bin/rm -f -- "$0"\nexec ' + shlex.join([str(launcher), str(folder)]) + '\n')
    try:
        temporary.chmod(0o700)
        subprocess.run(['/usr/bin/open', '-a', 'Terminal', str(temporary)], check=True)
    except (OSError, subprocess.SubprocessError):
        temporary.unlink(missing_ok=True)
        raise


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--install', action='store_true', help='Install the Finder Quick Action for this Mac user.')
    parser.add_argument('folders', nargs='*')
    args = parser.parse_args()
    if args.install:
        install(Path.home() / 'Library' / 'Services', Path(__file__).resolve())
        subprocess.run([PBS, '-update'], check=False)
        print('In Finder, right-click a folder and choose Share with Aura. Look under Services if Finder groups its actions.')
    else:
        if len(args.folders) != 1:
            raise ValueError('Select one folder in Finder.')
        start_share(resolve_folder(args.folders[0]))


if __name__ == '__main__':
    try:
        main()
    except (OSError, ValueError, subprocess.SubprocessError) as error:
        raise SystemExit(f'Aura Share: {error}')
