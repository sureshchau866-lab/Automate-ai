const {
  initializeTestEnvironment,
  assertFails,
  assertSucceeds,
} = require("@firebase/rules-unit-testing");
const { test, before, after, beforeEach } = require("node:test");
const fs = require("node:fs");

let testEnv;
const PROJECT_ID = process.env.GCP_PROJECT || "demo-no-project";
const ALICE_UID = "alice_studio_1";
const BOB_UID = "bob_studio_2";
const ONE_BILLION = 1000000000;

const [emulatorHost, emulatorPortStr] = (process.env.FIRESTORE_EMULATOR_HOST || "127.0.0.1:8085").split(":");
const emulatorPort = parseInt(emulatorPortStr, 10);

before(async () => {
  const rules = fs.readFileSync("./firestore.rules", "utf8");
  testEnv = await initializeTestEnvironment({
    projectId: PROJECT_ID,
    firestore: {
      rules,
      host: emulatorHost,
      port: emulatorPort,
    },
  });
});

after(async () => {
  if (testEnv) {
    await testEnv.cleanup();
  }
});

beforeEach(async () => {
  if (testEnv) {
    await testEnv.clearFirestore();
  }
});

test("Unauthenticated users cannot read or write wallets, transactions, or projects", async () => {
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  await assertFails(unauthDb.collection("users").doc(ALICE_UID).get());
  await assertFails(unauthDb.collection("users").doc(ALICE_UID).collection("transactions").get());
  await assertFails(unauthDb.collection("users").doc(ALICE_UID).collection("projects").get());
  await assertFails(
    unauthDb.collection("users").doc(ALICE_UID).set({
      userId: ALICE_UID,
      displayName: "Alice",
      planName: "PRO_1B_MONTHLY",
      monthlyQuota: ONE_BILLION,
      creditsRemaining: ONE_BILLION,
      creditsUsed: 0,
      billingCycleKey: "2026-12",
      syncStatus: "SYNCED",
      sessionVerified: true,
      createdAt: new Date(Date.now() - 1000),
      updatedAt: new Date(Date.now() - 1000),
    })
  );
});

test("Owner can create 1B monthly wallet, consume credits atomically, and reset on new billing cycle", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const created = new Date(Date.now() - 5000);

  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).set({
      userId: ALICE_UID,
      displayName: "Alice Creator",
      email: "alice@example.com",
      planName: "PRO_1B_MONTHLY",
      monthlyQuota: ONE_BILLION,
      creditsRemaining: ONE_BILLION,
      creditsUsed: 0,
      billingCycleKey: "2026-12",
      syncStatus: "SYNCED",
      sessionVerified: true,
      createdAt: created,
      updatedAt: created,
    })
  );

  // Spend 45,000 credits (keeping creditsRemaining + creditsUsed == 1B)
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).update({
      creditsRemaining: ONE_BILLION - 45000,
      creditsUsed: 45000,
      syncStatus: "SYNCED",
      updatedAt: new Date(Date.now() - 1000),
    })
  );

  // Reject inconsistent math (creditsRemaining + creditsUsed != 1B)
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).update({
      creditsRemaining: ONE_BILLION,
      creditsUsed: 45000,
      syncStatus: "SYNCED",
      updatedAt: new Date(Date.now() - 500),
    })
  );

  // Reject ghost field injection
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).update({
      creditsRemaining: ONE_BILLION - 50000,
      creditsUsed: 50000,
      isAdmin: true,
      syncStatus: "SYNCED",
      updatedAt: new Date(Date.now() - 500),
    })
  );

  // Reject future timestamp
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).update({
      creditsRemaining: ONE_BILLION - 50000,
      creditsUsed: 50000,
      syncStatus: "SYNCED",
      updatedAt: new Date(Date.now() + 60000),
    })
  );

  // Valid billing cycle monthly reset to 1B
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).update({
      creditsRemaining: ONE_BILLION,
      creditsUsed: 0,
      billingCycleKey: "2027-01",
      syncStatus: "SYNCED",
      updatedAt: new Date(Date.now() - 100),
    })
  );
});

test("Cross-user isolation blocks Bob from reading or modifying Alice wallet, ledger, or projects", async () => {
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const db = ctx.firestore();
    const ts = new Date(Date.now() - 10000);
    await db.collection("users").doc(ALICE_UID).set({
      userId: ALICE_UID,
      displayName: "Alice",
      planName: "PRO_1B_MONTHLY",
      monthlyQuota: ONE_BILLION,
      creditsRemaining: ONE_BILLION,
      creditsUsed: 0,
      billingCycleKey: "2026-12",
      syncStatus: "SYNCED",
      sessionVerified: true,
      createdAt: ts,
      updatedAt: ts,
    });
    await db.collection("users").doc(ALICE_UID).collection("projects").doc("proj_1").set({
      userId: ALICE_UID,
      title: "Hero Character",
      studioMode: "CHARACTER",
      artStyle: "2D Cartoon",
      prompt: "Friendly fox animator",
      outputText: "Sheet ready",
      creditsCost: 12500,
      createdAt: ts,
      updatedAt: ts,
    });
  });

  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  await assertFails(bobDb.collection("users").doc(ALICE_UID).get());
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("transactions").get());
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("projects").get());
  await assertFails(
    bobDb.collection("users").doc(ALICE_UID).collection("projects").doc("proj_1").delete()
  );
});

test("Owner can create and query immutable credit ledger transactions and manage projects", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const ts = new Date(Date.now() - 2000);

  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("transactions").doc("tx_1").set({
      userId: ALICE_UID,
      actionType: "SCENE_IMAGE",
      title: "Cyberpunk Alley Scene",
      modelUsed: "gemini-nano-banana-2.1",
      creditsDelta: -45000,
      balanceAfter: ONE_BILLION - 45000,
      status: "COMMITTED",
      createdAt: ts,
      updatedAt: ts,
    })
  );

  // Ledger is append-only (update and delete must fail)
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).collection("transactions").doc("tx_1").update({
      creditsDelta: 0,
    })
  );
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).collection("transactions").doc("tx_1").delete()
  );

  // List subcollection matches Kotlin query
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("transactions").get()
  );

  // Create and list project (NO `id` field inside document body)
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("projects").doc("proj_1").set({
      userId: ALICE_UID,
      title: "Cyberpunk Alley",
      studioMode: "SCENE",
      artStyle: "Anime Cel",
      prompt: "Rainy neon alley background for 2D scene",
      outputText: "Scene generated",
      creditsCost: 45000,
      createdAt: ts,
      updatedAt: ts,
    })
  );

  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).collection("projects").doc("proj_bad").set({
      id: "proj_bad",
      userId: ALICE_UID,
      title: "Bad ID Field",
      studioMode: "SCENE",
      artStyle: "Anime Cel",
      prompt: "Test",
      creditsCost: 1000,
      createdAt: ts,
      updatedAt: ts,
    })
  );

  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("projects").get()
  );
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("projects").doc("proj_1").delete()
  );
});
