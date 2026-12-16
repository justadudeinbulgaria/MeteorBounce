import test from "node:test";
import assert from "node:assert/strict";
import fs from "node:fs";
import path from "node:path";
import {bootstrapApp} from "../src/integration/app_bootstrap.ts";

const THEME_ROOT = path.resolve(import.meta.dirname, "..");

test("bootstrapApp registers socketReady and virtualScreen listeners BEFORE awaiting metadata/theme/storage", async () => {
    const order = [];
    const handlers = new Map();

    await bootstrapApp({
        isStatic: false,
        socketOpen: () => false,
        listenAlways: (name, cb) => {
            order.push(`listen:${name}`);
            handlers.set(name, cb);
            return () => {};
        },
        getMetadata: async () => {
            order.push("await:metadata");
            return {id: "liquidbounce", colors: {Tint: "#120a24"}};
        },
        getTheme: async () => {
            order.push("await:theme");
            return {colors: {accent: 0xff8641d9, tint: 0xff120a24}};
        },
        insertPersistentData: async () => {
            order.push("await:storage");
        },
        applyAccentColor: () => {},
        applyTintColor: () => {},
        getVirtualScreen: async () => {
            order.push("await:virtualScreen");
            return {name: "title"};
        },
        changeRoute: async (name) => {
            order.push(`route:${name}`);
        },
        confirmVirtualScreen: async (name) => {
            order.push(`confirm:${name}`);
        },
    });

    const firstAwaitIdx = order.findIndex((entry) => entry.startsWith("await:"));
    assert.ok(order.indexOf("listen:socketReady") < firstAwaitIdx, `socketReady must register before awaits: ${order}`);
    assert.ok(order.indexOf("listen:virtualScreen") < firstAwaitIdx, `virtualScreen must register before awaits: ${order}`);
    assert.ok(order.includes("route:title"), `must navigate to title: ${order}`);
    assert.ok(order.includes("confirm:title"), `must confirm title screen: ${order}`);
});

test("bootstrapApp survives metadata/theme/storage errors and retries transient getVirtualScreen failures", async () => {
    const routes = [];
    const confirmed = [];
    let vsCalls = 0;

    await bootstrapApp({
        isStatic: false,
        socketOpen: () => true,
        listenAlways: () => () => {},
        getMetadata: async () => {
            throw new Error("metadata transient error");
        },
        getTheme: async () => {
            throw new Error("theme transient error");
        },
        insertPersistentData: async () => {
            throw new Error("storage transient error");
        },
        applyAccentColor: () => {},
        applyTintColor: () => {},
        getVirtualScreen: async () => {
            vsCalls++;
            if (vsCalls < 3) {
                throw new Error("interop warming up");
            }
            return {name: "title"};
        },
        changeRoute: async (name) => {
            routes.push(name);
        },
        confirmVirtualScreen: async (name) => {
            confirmed.push(name);
        },
        retryDelaysMs: [1, 1, 1],
    });

    assert.equal(vsCalls, 3);
    assert.deepEqual(routes, ["title"]);
    assert.deepEqual(confirmed, ["title"]);
});

test("bootstrapApp does not prematurely confirm 'loading' (Loading.svelte confirms after OffscreenCanvas ready)", async () => {
    const routes = [];
    const confirmed = [];

    await bootstrapApp({
        isStatic: false,
        socketOpen: () => false,
        listenAlways: () => () => {},
        getMetadata: async () => ({id: "liquidbounce", colors: {Tint: "#120a24"}}),
        getTheme: async () => ({colors: {accent: 0xff8641d9, tint: 0xff120a24}}),
        insertPersistentData: async () => {},
        applyAccentColor: () => {},
        applyTintColor: () => {},
        getVirtualScreen: async () => ({name: "loading"}),
        changeRoute: async (name) => {
            routes.push(name);
        },
        confirmVirtualScreen: async (name) => {
            confirmed.push(name);
        },
    });

    assert.deepEqual(routes, ["loading"]);
    assert.deepEqual(confirmed, []);
});

test("App.svelte delegates startup to bootstrapApp and registers socketOpen + confirmVirtualScreen", () => {
    const appSrc = fs.readFileSync(path.join(THEME_ROOT, "src/App.svelte"), "utf8");
    assert.match(appSrc, /bootstrapApp/);
    assert.match(appSrc, /confirmVirtualScreen/);
    assert.match(appSrc, /socketOpen/);
});
