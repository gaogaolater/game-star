import { randomBytes } from "node:crypto";
import { Room, Server, ServerError } from "@colyseus/core";
import { RedisDriver } from "@colyseus/redis-driver";
import { RedisPresence } from "@colyseus/redis-presence";
import { WebSocketTransport } from "@colyseus/ws-transport";

const INPUT = 1, CHAT = 2, READY = 4, PEER_LEFT = 5;
const PAUSED = 1 << 16;
const HASH = /^[a-f0-9]{64}$/;

class Game4Room extends Room {
  maxClients = 2;
  maxMessagesPerSecond = 512;
  // This room has no Schema state. Tick the room clock at 4 Hz while inputs relay immediately.
  patchRate = 250;
  finished = false;
  started = false;
  sequences = new Map();

  async onCreate(game) {
    if (typeof game.rom !== "string" || !HASH.test(game.rom) ||
        typeof game.core !== "string" || !HASH.test(game.core) ||
        typeof game.driver !== "string" || game.driver.length > 255) {
      throw new ServerError(4216, "Invalid game metadata");
    }
    this.game = { rom: game.rom, core: game.core, driver: game.driver };
    this.roomId = randomBytes(18).toString("base64url");
    await this.setPrivate();
    this.clock.setTimeout(() => {
      if (!this.started) void this.disconnect();
    }, 5 * 60 * 1000);
    this.onMessageBytes(INPUT, (client, bytes) => {
      const peer = this.clients.find(other => other !== client);
      if (!this.started || this.finished || !peer) return;
      const sequence = this.sequences.get(client);
      if (bytes.length !== 12 || bytes.readBigUInt64BE(0) !== sequence ||
          (bytes.readUInt32BE(8) & ~(PAUSED | 0xffff)) !== 0 ||
          sequence - this.sequences.get(peer) >= 64n) {
        client.leave(4002, "Invalid frame input");
        return;
      }
      this.sequences.set(client, sequence + 1n);
      peer.sendBytes(INPUT, bytes);
    });
    this.onMessageBytes(CHAT, (client, bytes) => {
      const peer = this.clients.find(other => other !== client);
      if (this.started && !this.finished && peer && bytes.length > 0 &&
          bytes.length <= 1200 && bytes.toString("utf8").length <= 300) {
        peer.sendBytes(CHAT, bytes);
      }
    });
  }

  onAuth(_client, game) {
    if (this.finished) throw new ServerError(4212, "Room closed");
    if (game.rom !== this.game.rom || game.core !== this.game.core || game.driver !== this.game.driver) {
      throw new ServerError(4216, "Game ROM, core or arcade driver differs");
    }
    return true;
  }

  onJoin(client) {
    this.sequences.set(client, 0n);
    if (this.sequences.size === 2) {
      this.started = true;
      this.broadcast(READY, Buffer.alloc(0));
    }
  }

  onLeave(client) {
    if (!this.sequences.delete(client) || this.finished) return;
    this.finished = true;
    this.broadcast(PEER_LEFT, Buffer.alloc(0));
    void this.disconnect();
  }
}

const port = Number(process.env.PORT ?? 2567);
const redis = process.env.REDIS_URL;
const publicAddress = process.env.PUBLIC_ADDRESS;
if (redis && !publicAddress) throw new Error("PUBLIC_ADDRESS is required with REDIS_URL");

const server = new Server({
  transport: new WebSocketTransport({ maxPayload: 2048, perMessageDeflate: false }),
  ...(redis && { presence: new RedisPresence(redis), driver: new RedisDriver(redis), publicAddress }),
});
server.define("game4", Game4Room);
await server.listen(port, "0.0.0.0");
console.log(`Game4 Colyseus listening on port ${port}`);
