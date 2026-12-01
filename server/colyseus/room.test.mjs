import assert from "node:assert/strict";
import { spawn } from "node:child_process";
import { createServer } from "node:net";
import { once } from "node:events";
import { test } from "node:test";
import { Client } from "@colyseus/sdk";

const game = { rom: "a".repeat(64), core: "b".repeat(64), driver: "" };

async function start(t, redisUrl) {
  const listener = createServer().listen(0, "127.0.0.1");
  await once(listener, "listening");
  const { port } = listener.address();
  await new Promise(resolve => listener.close(resolve));
  const address = `127.0.0.1:${port}`;
  const child = spawn(process.execPath, ["server.mjs"], {
    cwd: new URL(".", import.meta.url),
    env: { ...process.env, PORT: port, REDIS_URL: redisUrl || "", PUBLIC_ADDRESS: address },
  });
  const exited = once(child, "exit");
  t.after(async () => { child.kill(); await exited; });
  child.stderr.pipe(process.stderr);
  await Promise.race([
    (async () => {
      for await (const chunk of child.stdout) {
        if (chunk.toString().includes("Game4 Colyseus listening")) return;
      }
      assert.fail("Colyseus exited before listening");
    })(),
    exited.then(() => assert.fail("Colyseus failed to start")),
  ]);
  return { address, endpoint: `http://${address}` };
}

async function seat(endpoint, path) {
  const response = await fetch(`${endpoint}/matchmake/${path}`, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify(game),
  });
  assert.equal(response.status, 200);
  return response.json();
}

function message(room, type) {
  return new Promise((resolve, reject) => {
    const timer = setTimeout(() => reject(new Error(`Missing room message ${type}`)), 3000);
    room.onMessage(type, bytes => { clearTimeout(timer); resolve(Buffer.from(bytes)); });
  });
}

test("private two-player room validates, relays binary input and chat, and closes on leave", { timeout: 15000 }, async t => {
  const { endpoint } = await start(t);
  const client = new Client(endpoint);
  const host = await client.create("game4", game);
  t.after(() => host.leave());
  await assert.rejects(client.joinById(host.roomId, { ...game, rom: "c".repeat(64) }), /differs/);
  const hostReady = message(host, 4);
  const guest = await client.joinById(host.roomId, game);
  t.after(() => guest.leave());
  await hostReady;
  await assert.rejects(client.joinById(host.roomId, game));

  const input = Buffer.alloc(12);
  input.writeUInt32BE(0x10001, 8);
  const received = message(host, 1);
  guest.sendBytes(1, input);
  assert.deepEqual(await received, input);

  const chat = message(guest, 2);
  host.sendBytes(2, Buffer.from("开始游戏"));
  assert.equal((await chat).toString(), "开始游戏");

  const leave = message(host, 5);
  await guest.leave();
  assert.equal((await leave).length, 0);
});

const redis = process.env.GAME4_TEST_REDIS_URL;
test("two matchmaker nodes resolve the same room and route inputs to its owner", { skip: !redis, timeout: 20000 }, async t => {
  const a = await start(t, redis);
  const b = await start(t, redis);
  const hostSeat = await seat(a.endpoint, "create/game4");
  const host = await new Client(a.endpoint).consumeSeatReservation(hostSeat);
  t.after(() => host.leave());
  const ready = message(host, 4);
  assert.ok([a.address, b.address].includes(hostSeat.publicAddress));
  const other = hostSeat.publicAddress === a.address ? b : a;
  const guestSeat = await seat(other.endpoint, `joinById/${host.roomId}`);
  assert.equal(guestSeat.processId, hostSeat.processId);
  assert.equal(guestSeat.publicAddress, hostSeat.publicAddress);
  const guest = await new Client(other.endpoint).consumeSeatReservation(guestSeat);
  t.after(() => guest.leave());
  await ready;
  const received = message(guest, 1);
  host.sendBytes(1, Buffer.alloc(12));
  assert.deepEqual(await received, Buffer.alloc(12));
});
