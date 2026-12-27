import unittest
from scripts.fullstack_session import start, stop, local


class SessionTest(unittest.TestCase):
    def test_rollback_only_matching_executions(self):
        events = []
        targets = [{'endpoint':'WS', 'script':'dev', 'url':'http://127.0.0.1:5173'},
                   {'endpoint':'IDEA', 'configuration':'api', 'url':'http://127.0.0.1:8080'}]
        def invoke(env, name, **args):
            events.append(name)
            if name == 'ws_run_status':
                return {'scripts':[{'script':'dev','running':True,'execution':'5'}]}
            if name == 'idea_application_start':
                raise RuntimeError('failed')
            return {'execution':'5'}
        owned = []
        with self.assertRaises(RuntimeError):
            start({'targets':targets}, owned, invoke, lambda url: bool(owned))
        stop(owned, invoke)
        self.assertEqual(events[-1], 'ws_script_release')
        stop([(targets[0],'6')], invoke)
        self.assertEqual(events.count('ws_script_release'), 1)

    def test_preflight(self):
        with self.assertRaises(ValueError):
            local('https://example.org:80/')
        with self.assertRaises(RuntimeError):
            start({'targets':[{'script':'dev','url':'http://127.0.0.1:80'}]}, [], None, lambda url: True)
