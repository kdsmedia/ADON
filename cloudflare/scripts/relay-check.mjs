// Exercises DeviceRoom routing without workerd. The shim links the two halves of a
// WebSocketPair the way the runtime does: send() on one side fires 'message' on the other.
import { DeviceRoom } from '../src/worker-standalone.js';

globalThis.Response = class {
  constructor(body, init = {}) {
    this.body = body;
    this.status = init.status ?? 200;
    this.webSocket = init.webSocket ?? null;
  }
};

function half() {
  const listeners = {};
  const socket = {
    received: [],
    closed: false,
    peer: null,
    accept() {},
    send(data) { socket.peer.received.push(data); socket.peer.fire('message', { data }); },
    close(code, reason) { socket.closed = true; },
    addEventListener(type, fn) { (listeners[type] ||= []).push(fn); },
    fire(type, event) { (listeners[type] || []).forEach((fn) => fn(event)); },
    // What the outside world does: deliver an event to the far side.
    emit(type, event) { socket.peer.fire(type, event); },
  };
  return socket;
}

function pair() {
  const a = half();
  const b = half();
  a.peer = b;
  b.peer = a;
  return [a, b];
}

const room = new DeviceRoom({}, {});
const open = async (role) => {
  let sockets = null;
  globalThis.WebSocketPair = function () {
    sockets = pair();
    return sockets;
  };
  await room.fetch({
    headers: { get: (h) => (h === 'Upgrade' ? 'websocket' : null) },
    url: `https://x/proyeksi/dev1?role=${role}`,
  });
  return sockets[0];
};

let failures = 0;
const assert = (ok, msg) => {
  console.log((ok ? 'OK   ' : 'GAGAL') + ' ' + msg);
  if (!ok) failures++;
};

const viewer = await open('viewer');
const device = await open('device');

const frame = new Uint8Array([4, 1, 9, 9, 9]);
device.emit('message', { data: frame });
assert(viewer.received.includes(frame), 'frame biner HP sampai ke panel');

device.received.length = 0;
viewer.emit('message', { data: 't100,200' });
assert(device.received.includes('t100,200'), 'perintah tap panel sampai ke HP');

viewer.received.length = 0;
device.emit('close', {});
assert(
  viewer.received.some((d) => typeof d === 'string' && d.includes('device-offline')),
  'panel diberi tahu saat HP terputus',
);

const device2 = await open('device');
const viewer2 = await open('viewer');
assert(
  device2.received.some((d) => typeof d === 'string' && d.includes('viewer-joined')),
  'HP diberi tahu saat panel menyambung',
);
assert(viewer2.received.some((d) => typeof d === 'string' && d.includes('device-online')), 'panel tahu HP online');

process.exit(failures ? 1 : 0);
