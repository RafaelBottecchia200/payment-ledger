const find = (selector) => document.querySelector(selector);
const amount = find("#amount");
const key = find("#key");
const notice = find("#notice");
let wallet = localStorage.getItem("ledger-wallet");
let walletChange = 0;
let latestRefresh = 0;

const money = new Intl.NumberFormat("en", { currency: "BRL", style: "currency" });
const shortId = (id) => id.slice(0, 8);
const formatted = (cents) => money.format(cents / 100);

async function request(path, options) {
  const response = await fetch(path, options);
  if (!response.ok) {
    if (response.status === 409) throw new Error("This key already belongs to a payment with a different amount.");
    throw new Error(`Request failed (HTTP ${response.status}).`);
  }
  return response.json();
}

function render(selector, records, describe) {
  const feed = find(selector);
  feed.replaceChildren();
  if (!records.length) {
    const empty = document.createElement("p");
    empty.textContent = "No records yet.";
    feed.append(empty);
  }
  for (const record of records) {
    const [title, detail] = describe(record);
    const row = document.createElement("div");
    row.className = "row";
    const label = document.createElement("b");
    label.textContent = title;
    const value = document.createElement("code");
    value.textContent = detail;
    row.append(label, value);
    feed.append(row);
  }
}

async function refresh() {
  if (!wallet) return;
  const generation = walletChange;
  const refreshId = ++latestRefresh;
  const data = await request("/api/wallets/" + wallet);
  if (generation !== walletChange || refreshId !== latestRefresh) return;
  find("#balance").textContent = formatted(data.wallet.balance);
  find("#pending").textContent = data.payments.filter((p) => p.status === "PENDING").length;
  find("#debits").textContent = data.wallet.version;
  render("#payments", data.payments, (p) => [formatted(p.amount), `${p.status} · ${shortId(p.id)}`]);
  render("#entries", data.entries, (p) => ["−" + formatted(p.amount), shortId(p.payment_id)]);
  render("#deliveries", data.deliveries, (p) => [p.outcome, shortId(p.payment_id)]);
}

async function newWallet() {
  const created = await request("/api/wallets", { method: "POST" });
  wallet = created.id;
  walletChange++;
  localStorage.setItem("ledger-wallet", wallet);
  key.value = crypto.randomUUID();
  await refresh();
}

function submit(id, requestKey, cents) {
  return request(`/api/wallets/${id}/payments`, {
    method: "POST",
    headers: { "Content-Type": "application/json", "Idempotency-Key": requestKey },
    body: JSON.stringify({ amount: cents }),
  });
}

async function run(button, action) {
  button.disabled = true;
  try {
    await action();
  } catch (error) {
    notice.textContent = error.message;
  } finally {
    button.disabled = false;
  }
}

key.value = crypto.randomUUID();
find("#new-wallet").addEventListener("click", (event) =>
  run(event.currentTarget, async () => {
    await newWallet();
    notice.textContent = "New wallet opened with BRL 100.00.";
  }),
);
find("#payment").addEventListener("submit", (event) => {
  event.preventDefault();
  run(event.submitter, async () => {
    if (!wallet) await newWallet();
    const payment = await submit(wallet, key.value, Math.round(Number(amount.value) * 100));
    notice.textContent = `Payment ${shortId(payment.id)} · ${payment.status}. Submit again to replay this key.`;
    await refresh();
  });
});
find("#race").addEventListener("click", (event) =>
  run(event.currentTarget, async () => {
    await newWallet();
    const current = wallet;
    await Promise.all([submit(current, crypto.randomUUID(), 8000), submit(current, crypto.randomUUID(), 8000)]);
    notice.textContent = "Two payments accepted for processing on a fresh BRL 100.00 wallet.";
    await refresh();
  }),
);
(async () => {
  try {
    await (wallet ? refresh() : newWallet());
  } catch (error) {
    notice.textContent = error.message;
  }
})();
setInterval(() => refresh().catch(() => {}), 1200);
