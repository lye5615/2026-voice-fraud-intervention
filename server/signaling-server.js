'use strict';

const http = require('node:http');
const os = require('node:os');
const { WebSocketServer, WebSocket } = require('ws');

function createSignalingServer({ port = 8080, host = '0.0.0.0', logger = console } = {}) {
  const rooms = new Map();
  const server = http.createServer((request, response) => {
    response.writeHead(200, { 'content-type': 'application/json' });
    response.end(JSON.stringify({ service: 'callguard-signaling', rooms: rooms.size }));
  });
  const wss = new WebSocketServer({ server });

  const send = (socket, payload) => {
    if (socket.readyState === WebSocket.OPEN) socket.send(JSON.stringify(payload));
  };
  const peerOf = (socket) => (rooms.get(socket.roomId) || []).find((client) => client !== socket);
  const leave = (socket, notify = true) => {
    if (!socket.roomId) return;
    const roomId = socket.roomId;
    const remaining = (rooms.get(roomId) || []).filter((client) => client !== socket);
    if (remaining.length) {
      rooms.set(roomId, remaining);
      if (notify) remaining.forEach((client) => send(client, { type: 'peer-left', roomId }));
    } else rooms.delete(roomId);
    socket.roomId = undefined;
  };

  wss.on('connection', (socket) => {
    socket.isAlive = true;
    socket.on('pong', () => { socket.isAlive = true; });
    socket.on('message', (buffer) => {
      let message;
      try { message = JSON.parse(buffer.toString()); }
      catch { return send(socket, { type: 'error', message: 'invalid JSON' }); }

      if (message.type === 'join') {
        const roomId = String(message.roomId || '').trim();
        if (!roomId) return send(socket, { type: 'error', message: 'roomId is required' });
        if (socket.roomId) leave(socket, false);
        const room = rooms.get(roomId) || [];
        if (room.length >= 2) return send(socket, { type: 'error', message: '방이 가득 찼습니다 (최대 2명).' });
        socket.roomId = roomId;
        socket.clientId = String(message.clientId || 'anonymous');
        room.push(socket);
        rooms.set(roomId, room);
        send(socket, { type: 'room-joined', roomId, role: room.length === 1 ? 'caller' : 'callee', peerCount: room.length });
        if (room.length === 2) room.forEach((client) => send(client, { type: 'peer-ready', roomId }));
        logger.log(`[room ${roomId}] joined (${room.length}/2)`);
        return;
      }

      if (!socket.roomId || message.roomId !== socket.roomId) {
        return send(socket, { type: 'error', message: 'join a room before signaling' });
      }
      if (!['offer', 'answer', 'ice-candidate', 'hangup'].includes(message.type)) {
        return send(socket, { type: 'error', message: `unsupported message: ${message.type}` });
      }
      const peer = peerOf(socket);
      if (peer) send(peer, message);
      if (message.type === 'hangup') leave(socket, false);
    });
    socket.on('close', () => leave(socket, true));
    socket.on('error', (error) => logger.error('WebSocket client error', error));
  });

  const heartbeat = setInterval(() => {
    wss.clients.forEach((socket) => {
      if (!socket.isAlive) return socket.terminate();
      socket.isAlive = false;
      socket.ping();
    });
  }, 30000);
  heartbeat.unref();

  return {
    server,
    rooms,
    listen: () => new Promise((resolve) => server.listen(port, host, resolve)),
    close: () => new Promise((resolve) => {
      clearInterval(heartbeat);
      wss.clients.forEach((socket) => socket.terminate());
      wss.close(() => server.close(resolve));
    })
  };
}

function lanAddresses() {
  return Object.values(os.networkInterfaces()).flat().filter((address) =>
    address && address.family === 'IPv4' && !address.internal
  ).map((address) => address.address);
}

if (require.main === module) {
  const instance = createSignalingServer();
  instance.listen().then(() => {
    console.log('CallGuard signaling server listening on 0.0.0.0:8080');
    lanAddresses().forEach((address) => console.log(`Android server address: ws://${address}:8080`));
  });
}

module.exports = { createSignalingServer };
