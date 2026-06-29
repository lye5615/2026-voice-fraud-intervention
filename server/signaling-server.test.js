'use strict';

const test = require('node:test');
const assert = require('node:assert/strict');
const WebSocket = require('ws');
const { createSignalingServer } = require('./signaling-server');

function nextMessage(socket, expectedType) {
  return new Promise((resolve, reject) => {
    const timeout = setTimeout(() => reject(new Error(`timeout waiting for ${expectedType}`)), 2000);
    const listener = (buffer) => {
      const message = JSON.parse(buffer.toString());
      if (message.type !== expectedType) return;
      clearTimeout(timeout);
      socket.off('message', listener);
      resolve(message);
    };
    socket.on('message', listener);
  });
}

function connect(url) {
  return new Promise((resolve, reject) => {
    const socket = new WebSocket(url);
    socket.once('open', () => resolve(socket));
    socket.once('error', reject);
  });
}

test('assigns roles, relays signaling, rejects third peer and reports leave', async (t) => {
  const app = createSignalingServer({ port: 0, host: '127.0.0.1', logger: { log() {}, error() {} } });
  await app.listen();
  t.after(() => app.close());
  const { port } = app.server.address();
  const url = `ws://127.0.0.1:${port}`;
  const caller = await connect(url);
  const callee = await connect(url);
  const third = await connect(url);
  t.after(() => [caller, callee, third].forEach((socket) => socket.terminate()));

  caller.send(JSON.stringify({ type: 'join', roomId: 'demo', clientId: 'a' }));
  assert.equal((await nextMessage(caller, 'room-joined')).role, 'caller');
  const callerReady = nextMessage(caller, 'peer-ready');
  const calleeJoined = nextMessage(callee, 'room-joined');
  const calleeReady = nextMessage(callee, 'peer-ready');
  callee.send(JSON.stringify({ type: 'join', roomId: 'demo', clientId: 'b' }));
  assert.equal((await calleeJoined).role, 'callee');
  await callerReady;
  await calleeReady;

  const offer = nextMessage(callee, 'offer');
  caller.send(JSON.stringify({ type: 'offer', roomId: 'demo', sdp: 'offer-sdp' }));
  assert.equal((await offer).sdp, 'offer-sdp');

  third.send(JSON.stringify({ type: 'join', roomId: 'demo', clientId: 'c' }));
  assert.match((await nextMessage(third, 'error')).message, /최대 2명/);

  const left = nextMessage(caller, 'peer-left');
  callee.close();
  await left;
});
