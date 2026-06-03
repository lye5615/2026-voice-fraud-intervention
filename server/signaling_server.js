const WebSocket = require('ws');

const wss = new WebSocket.Server({ port: 8080 }, () => {
    console.log("WebSocket Signaling Server is running on port 8080");
});

// Map roomIds to sets of socket connections
const rooms = new Map();

wss.on('connection', (ws) => {
    let currentRoomId = null;

    ws.on('message', (message) => {
        try {
            const data = JSON.parse(message);
            console.log("Received:", data);

            switch (data.type) {
                case 'join':
                    currentRoomId = data.roomId;
                    if (!rooms.has(currentRoomId)) {
                        rooms.set(currentRoomId, new Set());
                    }
                    rooms.get(currentRoomId).add(ws);
                    console.log(`User joined room: ${currentRoomId}. Total users: ${rooms.get(currentRoomId).size}`);
                    break;

                case 'offer':
                case 'answer':
                case 'candidate':
                case 'leave':
                    // Relay to all other peers in the same room
                    if (currentRoomId && rooms.has(currentRoomId)) {
                        rooms.get(currentRoomId).forEach((client) => {
                            if (client !== ws && client.readyState === WebSocket.OPEN) {
                                client.send(JSON.stringify(data));
                            }
                        });
                    }
                    if (data.type === 'leave') {
                        cleanUp(ws, currentRoomId);
                        currentRoomId = null;
                    }
                    break;
            }
        } catch (e) {
            console.error("Error handling message:", e);
        }
    });

    ws.on('close', () => {
        if (currentRoomId) {
            cleanUp(ws, currentRoomId);
        }
        console.log("Client disconnected");
    });

    ws.on('error', (err) => {
        console.error("Socket error:", err);
    });
});

function cleanUp(ws, roomId) {
    if (rooms.has(roomId)) {
        const room = rooms.get(roomId);
        room.delete(ws);
        console.log(`User left room: ${roomId}. Remaining users: ${room.size}`);
        if (room.size === 0) {
            rooms.delete(roomId);
            console.log(`Room ${roomId} destroyed.`);
        } else {
            // Notify other clients in the room that this user left
            room.forEach((client) => {
                if (client.readyState === WebSocket.OPEN) {
                    client.send(JSON.stringify({ type: 'leave' }));
                }
            });
        }
    }
}
