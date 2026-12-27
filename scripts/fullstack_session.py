"""Run a local ReDebug session using project-specific MCP endpoints."""
import argparse
import http.client
import json
import os
import socket
import sys
import time
import webbrowser
from urllib.parse import urlsplit


def local(url):
    parts = urlsplit(url)
    if (parts.scheme not in ('http', 'https') or parts.hostname != '127.0.0.1'
            or not parts.port or parts.username is not None):
        raise ValueError('Explicit loopback URL and port required')
    return parts


def call(endpoint, tool, **args):
    port = int(os.environ[endpoint + '_PORT'])
    token = os.environ[endpoint + '_TOKEN']
    connection = http.client.HTTPConnection('127.0.0.1', port, timeout=40)
    try:
        body = json.dumps(dict(jsonrpc='2.0', id=1, method='tools/call',
                               params=dict(name=tool, arguments=args)))
        connection.request('POST', '/mcp', body, {'Authorization': 'Bearer ' + token,
                                                  'Content-Type': 'application/json'})
        reply = connection.getresponse()
        if reply.status != 200:
            raise RuntimeError(f'{tool}: HTTP {reply.status}')
        result = json.loads(reply.read())['result']
        if result.get('isError'):
            raise RuntimeError(f'{tool} failed. Check IDE configuration and active processes.')
        return json.loads(result['content'][0]['text'])
    finally:
        connection.close()


def ready(url):
    try:
        with socket.create_connection(('127.0.0.1', local(url).port), timeout=1):
            return True
    except OSError:
        return False


def start(config, owned, invoke=call, listening=ready):
    targets = config['targets']
    ports = [local(t['url']).port for t in targets]
    if len(set(ports)) != len(ports):
        raise ValueError('Duplicate port')
    if config.get('browser'):
        local(config['browser'])
    for t in targets:
        if ('script' in t) == ('configuration' in t):
            raise ValueError('Specify either script or configuration')
        if listening(t['url']):
            raise RuntimeError('Port already in use, leaving existing services untouched')
    for t in targets:
        env = t['endpoint']
        frontend = 'script' in t
        if frontend:
            result = invoke(env, 'ws_script_ensure', script=t['script'])
        else:
            result = invoke(env, 'idea_application_start', configuration=t['configuration'],
                            mode=t.get('mode', 'debug'))
        execution = result['execution']
        if not execution.isdecimal() or int(execution) <= 0:
            raise RuntimeError('No execution identity. Inspect the IDE before retrying.')
        owned.append((t, execution))
        deadline = time.monotonic() + 40
        while time.monotonic() < deadline:
            process = lookup(t, execution, invoke)
            if process and listening(t['url']):
                if not frontend:
                    invoke(env, 'idea_application_wait_for_listener', process=process['process'],
                           url=t['url'], timeoutMs=5000)
                break
            time.sleep(.4)
        else:
            raise TimeoutError('Listener or execution unavailable')


def lookup(t, execution, invoke):
    if 'script' in t:
        items = invoke(t['endpoint'], 'ws_run_status')['scripts']
        items = [s for s in items if s['script'] == t['script'] and s['running']]
    else:
        items = invoke(t['endpoint'], 'idea_application_list')['processes']
        items = [p for p in items if any(c['configuration'] == t['configuration']
                                         for c in p['configurations'])]
    matches = [p for p in items if p.get('execution') == execution]
    return matches[0] if len(matches) == 1 else None


def stop(owned, invoke=call):
    for t, execution in reversed(owned):
        try:
            item = lookup(t, execution, invoke)
            if not item:
                print('No unique matching process. Check IDE execution', execution, file=sys.stderr)
                continue
            if 'script' in t:
                invoke(t['endpoint'], 'ws_script_release', script=t['script'], execution=execution)
            else:
                invoke(t['endpoint'], 'idea_application_stop', process=item['process'])
        except Exception as error:
            print('Cleanup failed', execution, type(error).__name__, file=sys.stderr)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('config')
    with open(parser.parse_args().config, encoding='utf8') as source:
        config = json.load(source)
    owned = []
    try:
        start(config, owned)
        if config.get('browser'):
            webbrowser.open(config['browser'])
        input('Ready. Press Enter to release this session. ')
    finally:
        stop(owned)
