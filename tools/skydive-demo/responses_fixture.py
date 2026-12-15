"""Loopback-only Responses fixture for the optional Android Rust integration test."""
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import base64
import json
import re


def plan(request):
    names = {t.get('name') for t in request['tools'] if t.get('type') == 'function'}
    expected = {'skydive_' + x for x in ['observe', 'tap', 'swipe', 'back', 'type']}
    assert expected <= names and not names.intersection({'write_file', 'sandbox_tap', 'read_file'}), names
    results = [it['output'] for it in request['input'] if it['type'] == 'function_call_output']
    print('tools', sorted(expected), 'outputs', len(results), flush=True)
    if not results:
        name, args = 'skydive_observe', {}
    else:
        parts = results[-1]
        assert isinstance(parts, list), str(parts)[:160]
        data = json.loads(next(p['text'] for p in parts if p['type'] == 'input_text'))
        jpg = next(p['image_url'] for p in parts if p['type'] == 'input_image')
        assert jpg.startswith('data:image/jpeg;base64,')
        raw = base64.b64decode(jpg.split(',', 1)[1], validate=True)
        assert raw.startswith(b'\xff\xd8') and raw.endswith(b'\xff\xd9')
        print('received JPEG', len(raw), 'changed', data['changed'], flush=True)
        if len(results) == 2:
            assert 'Count = 1' in data['controls'] and data['changed'] is True
            print('verified', flush=True)
            return dict(type='message', role='assistant', id='msg_verified', status='completed',
                        content=[dict(type='output_text', text='verified', annotations=[])])
        assert len(results) == 1
        bounds = re.search(r'\[(\d+),(\d+),(\d+),(\d+)\] Count\n', data['controls'])
        x0, y0, x1, y1 = map(int, bounds.groups())
        args = dict(frame=data['frame'], x=(x0+x1)//2, y=(y0+y1)//2)
        name = 'skydive_tap'
    return dict(type='function_call', name=name, arguments=json.dumps(args), id='fc_'+name,
                call_id='call_'+name, status='completed')


class Handler(BaseHTTPRequestHandler):
    def do_POST(self):
        if self.path != '/v1/responses':
            self.send_error(404)
            return
        n = int(self.headers['Content-Length'])
        if not 0 < n <= 4_000_000:
            self.send_error(413)
            return
        item = plan(json.loads(self.rfile.read(n)))
        rid = 'resp_' + item['id']
        response = dict(object='response', id=rid, status='in_progress', output=[])
        events = [
            dict(type='response.created', response=response),
            dict(type='response.output_item.added', output_index=0, item=item),
            dict(type='response.output_item.done', output_index=0, item=item),
            dict(type='response.completed', response=dict(response, status='completed', output=[item]))
        ]
        body = ''.join('event: '+e['type']+'\ndata: '+json.dumps(e)+'\n\n' for e in events).encode()
        self.send_response(200)
        self.send_header('Content-Type', 'text/event-stream')
        self.send_header('Content-Length', str(len(body)))
        self.end_headers()
        self.wfile.write(body)


if __name__ == '__main__':
    ThreadingHTTPServer(('127.0.0.1', 19879), Handler).serve_forever()
