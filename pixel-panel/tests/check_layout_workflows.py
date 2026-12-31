"""Review an already-open emulator app against its loopback fixture.

ANDROID_SERIAL must name an emulator. Start fixture_server.py and connect only
the emulator to that loopback endpoint first. This never launches a real phone
or connects to a physical printer. Leaves the review app idle when finished.
"""
import argparse
import json
import re
import subprocess
from pathlib import Path
from urllib.request import Request, urlopen
import xml.etree.ElementTree as ET
from check_controls import ADB, SERIAL, AGENT_DEVICE_COMMAND, adb, device, snapshot, tap, verify_fixture
from check_workflows import click, wait_text, wait_until


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--port', type=int, default=18725)
    parser.add_argument('--output', type=Path, default=Path('pixel-panel/.build/compact-review'))
    args = parser.parse_args()
    assert SERIAL and SERIAL.startswith('emulator-'), 'Select an emulator with ANDROID_SERIAL'
    args.output.mkdir(parents=True, exist_ok=True)
    endpoint = f'http://127.0.0.1:{args.port}'

    def get(path):
        with urlopen(endpoint + path, timeout=5) as r:
            return json.load(r)['result']

    def set_state(**objects):
        data = json.dumps(objects).encode()
        with urlopen(Request(endpoint + '/fixture/state', data=data,
                             headers={'Content-Type': 'application/json'}), timeout=5):
            pass

    def scripts():
        return [json.loads(r['body'])['script'] for r in get('/fixture/requests')
                if r['path'] == '/printer/gcode/script']

    def bounds(node):
        return tuple(map(int, re.findall(r'\d+', node.get('bounds'))))

    def find(root, label):
        return next(n for n in root.iter('node') if label in
                    (n.get('text'), n.get('content-desc')))

    def capture(name):
        root = snapshot()
        (args.output / (name + '.xml')).write_text(
            ET.tostring(root, encoding='unicode'), encoding='utf-8')
        if AGENT_DEVICE_COMMAND:
            device('screenshot', str((args.output / (name + '.png')).resolve()))
        else:
            (args.output / (name + '.png')).write_bytes(subprocess.check_output(
                [str(ADB), '-s', SERIAL, 'exec-out', 'screencap', '-p']))
        return root

    verify_fixture(args.port)
    objects = get('/printer/objects/list')['objects']
    original = get('/printer/objects/query?' + '&'.join(objects))['status']
    initial_requests = len(get('/fixture/requests'))
    try:
        set_state(print_stats={'state':'standby','filename':'','print_duration':0},
                  webhooks={'state':'ready'}, manual_probe={'is_active':False},
                  extruder={'temperature':22,'target':0,'can_extrude':False},
                  heater_bed={'temperature':23,'target':0},
                  toolhead={'homed_axes':'xyz','position':[60,60,5,0],
                            'axis_minimum':[0,0,-1.5],'axis_maximum':[120,120,120]})
        wait_text('Ready')
        root = capture('01-idle')
        nav = [bounds(find(root, 'Open ' + tab)) for tab in ['Home','Prepare','Files','Camera','More']]
        assert max(y[3]-y[1] for y in nav)-min(y[3]-y[1] for y in nav) <= 1, nav
        assert max(nav[i+1][1]-nav[i][3] for i in range(4))-min(nav[i+1][1]-nav[i][3] for i in range(4)) <= 1
        assert not any(n.get('text') in ('PREHEAT','Stored prints','Voron 0.2','Bed setup','RECENT PLATE') for n in root.iter('node'))
        nozzle = bounds(find(root,'Set nozzle temperature'))
        bed = bounds(find(root,'Set bed temperature'))
        stop = bounds(find(root,'Emergency stop'))
        rail_x = stop[0]
        assert nozzle[0::2] == bed[0::2] == stop[0::2] and nozzle[3] < bed[1]
        assert nav[-1][3] == stop[3]
        actions = [bounds(find(root, label)) for label in
                   ['Review print','Filament','Temperature presets','Emergency stop']]
        assert all(b[1::2] == stop[1::2] for b in actions)
        gaps = [actions[0][0]-nav[0][2]] + [b[0]-a[2] for a,b in zip(actions, actions[1:])]
        assert min(gaps) > 0 and max(gaps)-min(gaps) <= 1
        assert abs(bounds(find(root,'Print details'))[2] - actions[2][2]) <= 1
        image = bounds(find(root,'Model preview'))
        assert image[2] <= nozzle[0] and min(image[2]-image[0], image[3]-image[1]) >= 500, image
        assert not any(n.get('content-desc') in ('Home axes','XY movement speed','E movement speed')
                       for n in root.iter('node'))
        print('PASS: Home separates the plate, paired heaters and common actions', flush=True)

        tap('Print details')
        wait_text('Print details')
        tap('Close')
        before = len(scripts())
        tap('Temperature presets')
        tap('Heat ABS · 240° / 100°')
        wait_until(lambda: len(scripts()) == before+1, 'Home heat preset')
        assert scripts()[-1] == 'SET_HEATER_TEMPERATURE HEATER=extruder TARGET=240\nSET_HEATER_TEMPERATURE HEATER=heater_bed TARGET=100'
        tap('Temperature presets')
        tap('Turn heaters off')
        wait_until(lambda: len(scripts()) == before+2, 'Home cooldown')
        assert scripts()[-1] == 'TURN_OFF_HEATERS'
        tap('Prepare'); tap('Filament'); tap('PLA 200°'); tap('Home')
        print('PASS: preview opens its details; Heat contains working ABS and cooldown controls', flush=True)

        before = len(scripts())
        tap('Filament')
        wait_text('Change filament')
        tap('Load filament')
        wait_text('Heating to 200°')
        assert scripts()[before:] == ['SET_HEATER_TEMPERATURE HEATER=extruder TARGET=200']
        tap('Cancel heating')
        wait_until(lambda: len(scripts()) == before+2, 'cancel restored heater target')
        assert scripts()[-1] == 'SET_HEATER_TEMPERATURE HEATER=extruder TARGET=0'
        before = len(scripts())
        tap('Prepare')
        tap('Level')
        wait_text('Refresh the heightmap?')
        tap('Home & probe')
        wait_until(lambda: len(scripts()) == before+1, 'Level mesh command')
        assert scripts()[-1] == 'CALIBRATE_COMPENSATED_BED_MESH PROBE_COUNT=5'
        assert get('/printer/objects/query?manual_probe')['status']['manual_probe']['is_active'] is False
        print('PASS: cold Load heats without extruding, cancellation restores target, and Level refreshes only the compensated mesh', flush=True)

        tap('Home')
        # Vertical gestures on the temperature rows still commit only once on release.
        x,y,r,b = nozzle
        before = len(scripts())
        if AGENT_DEVICE_COMMAND: device('gesture', 'pan', str((x+r)//2), str((y+b)//2), '0', '168', '450')
        else: adb('shell','input','swipe',str((x+r)//2),str((y+b)//2),str((x+r)//2),str((y+b)//2+168),'450')
        wait_until(lambda: len(scripts()) == before+1, 'one heater gesture command')
        assert scripts()[-1] == 'SET_HEATER_TEMPERATURE HEATER=extruder TARGET=40'
        tap('Set nozzle temperature')
        wait_text('Nozzle temperature')
        tap('Custom target')
        wait_text('Nozzle target (°C)')
        keypad = capture('02-temperature-keypad')
        for n in keypad.iter('node'):
            if n.get('clickable') == 'true' and n.get('enabled') == 'true':
                a,b,c,d = bounds(n)
                assert c <= rail_x and b >= 0 and d <= 1080, (n.attrib, rail_x)
        if AGENT_DEVICE_COMMAND: device('back')
        else: adb('shell','input','keyevent','4')
        wait_text('Nozzle temperature')
        tap('Close')
        print('PASS: vertical heater gesture and keypad fit beside persistent emergency controls', flush=True)

        set_state(print_stats={'state':'printing','filename':'test-plate.gcode','print_duration':3760},
                  virtual_sdcard={'progress':.27},
                  extruder={'temperature':239.6,'target':240,'can_extrude':True},
                  heater_bed={'temperature':99.8,'target':100})
        wait_text('Printing')
        root = capture('03-printing')
        assert not any(n.get('text') in ('Live tuning','Speed','Flow','Z OFFSET') for n in root.iter('node'))
        plate = bounds(find(root, 'Print details'))
        preview_bounds = bounds(find(root, 'Model preview'))
        assert plate[1] <= preview_bounds[1] and plate[3] >= preview_bounds[3]
        tap('Print details')
        wait_text('Print details')
        tap('Close')
        tap('Tune print')
        wait_text('Tune this print')
        capture('04-tuning')
        before = len(scripts())
        tap('Closer −0.025')
        wait_until(lambda: len(scripts()) == before+1, 'live Z command')
        assert scripts()[-1] == 'SET_GCODE_OFFSET Z_ADJUST=-0.025 MOVE=1'
        tap('Speed 100%')
        wait_text('Speed (%)')
        tap('Clear')
        for digit in '115': tap('Digit '+digit)
        tap('Apply')
        wait_until(lambda: scripts()[-1] == 'M220 S115', 'precision speed applied')
        wait_text('115%')
        tap('Close')
        tap('Tune print')
        wait_text('Tune this print')
        tap('Close')
        assert not any(n.get('text') == 'Z offset' for n in snapshot().iter('node'))
        print('PASS: tuning stays behind one button; live Z and exact speed remain usable', flush=True)

        tap('Pause')
        wait_text('Print paused')
        root = capture('05-paused')
        assert not any(n.get('text') == 'Ready to resume' for n in root.iter('node'))
        before = len(scripts())
        tap('Filament')
        wait_text('Change filament')
        tap('Load filament')
        wait_until(lambda: len(scripts()) == before+1, 'hot Load shortcut')
        assert 'LOAD_FILAMENT\n' in scripts()[-1]
        tap('Unload filament')
        wait_until(lambda: len(scripts()) == before+2, 'hot Unload shortcut')
        assert 'UNLOAD_FILAMENT\n' in scripts()[-1]
        capture('06-paused-filament')
        tap('Home')
        tap('Resume')
        wait_text('Resume this print?')
        tap('Resume')
        wait_text('Printing')
        print('PASS: pause, filament access and resume preserve their workflow', flush=True)

        set_state(print_stats={'state':'standby','filename':''},
                  manual_probe={'is_active':False},
                  extruder={'temperature':22,'target':0,'can_extrude':False})
        wait_text('Ready')
        tap('Prepare')
        move = capture('07-move')
        assert all(any(n.get('content-desc') == label for n in move.iter('node')) for label in
                   ['Home axes','X +','X −','Y +','Y −','XY movement speed','Z movement speed','E movement speed'])
        assert bounds(find(move,'Emergency stop')) == stop
        assert bounds(find(move,'Set nozzle temperature')) == nozzle
        assert bounds(find(move,'Set bed temperature')) == bed
        assert [bounds(find(move, 'Open ' + tab)) for tab in ['Home','Prepare','Files','Camera','More']] == nav
        assert not any(n.get('text') == 'Bed setup' for n in snapshot().iter('node'))
        tap('More')
        tap('Maintenance')
        tap('Bed calibration')
        wait_text('Front / rear bed calibration')
        capture('08-bed-setup')
        tap('Start paper calibration')
        tap('Home & calibrate')
        wait_text('Front paper contact')
        capture('09-front-contact')
        click('Accept contact')
        wait_text('Rear paper contact')
        capture('10-rear-contact')
        click('Accept contact')
        wait_text('Calibration saved')
        tap('Files')
        tap('Print details: test-plate.gcode')
        wait_text('Print details')
        capture('11-print-details')
        tap('Close')
        print('PASS: paper calibration and Files details remain available without redundant Home navigation', flush=True)

        tap('Home')
        tap('Set nozzle temperature')
        tap('Custom target')
        wait_text('Nozzle target (°C)')
        # Native accessibility reports only the dialog window, so use saved
        # emergency bounds from the verified main screen, which stays fixed.
        a,b,c,d = stop
        if AGENT_DEVICE_COMMAND: device('press', str((a+c)//2), str((b+d)//2))
        else: adb('shell','input','tap',str((a+c)//2),str((b+d)//2))
        wait_until(lambda: any(r['path']=='/printer/emergency_stop'
                              for r in get('/fixture/requests')[initial_requests:]), 'emergency stop through keypad')
        wait_text('Printer shutdown')
        print('PASS: emergency stop works with keypad open', flush=True)
        tap('More'); tap('Maintenance'); tap('Restart Klipper'); tap('Restart Klipper')
        wait_text('Ready')
        tap('Home')
        print('PASS: review fixture recovery clears the emergency banner', flush=True)
        (args.output/'results.json').write_text(json.dumps({'passed':True,'serial':SERIAL,'physical_printer_commands':0},indent=2))
    finally:
        # Back closes a sheet; Home then returns to the normal review state.
        if AGENT_DEVICE_COMMAND: device('back')
        else: adb('shell','input','keyevent','4')
        set_state(**original)
        tap('Home')


if __name__ == '__main__':
    main()
