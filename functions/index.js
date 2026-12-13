const { onCall, HttpsError } = require("firebase-functions/v2/https");
const { defineSecret } = require("firebase-functions/params");
const { initializeApp } = require("firebase-admin/app");
const { getFirestore, FieldValue, Timestamp } = require("firebase-admin/firestore");
const nodemailer = require("nodemailer");

initializeApp();
const db = getFirestore();

const smtpHost = defineSecret("IDRAAK_SMTP_HOST");
const smtpPort = defineSecret("IDRAAK_SMTP_PORT");
const smtpUser = defineSecret("IDRAAK_SMTP_USER");
const smtpPassword = defineSecret("IDRAAK_SMTP_APP_PASSWORD");
const reportTo = defineSecret("IDRAAK_REPORT_TO");

const ALLOWED_CATEGORIES = new Set(["crash", "issue", "system_exit", "suspected_anr"]);
const MAX_REPORT_CHARS = 40000;
const DAILY_LIMIT = 8;

exports.submitDiagnosticReport = onCall({
  region: "asia-south1",
  enforceAppCheck: true,
  maxInstances: 5,
  timeoutSeconds: 30,
  memory: "256MiB",
  secrets: [smtpHost, smtpPort, smtpUser, smtpPassword, reportTo]
}, async (request) => {
  if (!request.auth || request.auth.token.firebase?.sign_in_provider !== "anonymous") {
    throw new HttpsError("unauthenticated", "An anonymous Firebase session is required.");
  }
  const data = request.data || {};
  const category = typeof data.category === "string" ? data.category : "";
  const report = typeof data.report === "string" ? data.report : "";
  if (!ALLOWED_CATEGORIES.has(category)) {
    throw new HttpsError("invalid-argument", "Unsupported diagnostic category.");
  }
  if (!report.trim() || report.length > MAX_REPORT_CHARS) {
    throw new HttpsError("invalid-argument", "Diagnostic report is empty or too large.");
  }
  if (data.appId !== "com.idraak.quantum") {
    throw new HttpsError("permission-denied", "Unexpected application id.");
  }

  const uid = request.auth.uid;
  const day = new Date().toISOString().slice(0, 10);
  const quotaRef = db.collection("_diagnosticQuotas").doc(uid + "_" + day);
  const reportRef = db.collection("diagnosticReports").doc();

  await db.runTransaction(async (tx) => {
    const quota = await tx.get(quotaRef);
    const count = quota.exists ? Number(quota.get("count") || 0) : 0;
    if (count >= DAILY_LIMIT) {
      throw new HttpsError("resource-exhausted", "Daily diagnostic upload limit reached.");
    }
    tx.set(quotaRef, {
      count: count + 1,
      expiresAt: Timestamp.fromDate(new Date(Date.now() + 3 * 24 * 60 * 60 * 1000))
    }, { merge: true });
    tx.create(reportRef, {
      category,
      report,
      appId: data.appId,
      appVersion: String(data.appVersion || "unknown").slice(0, 80),
      androidApi: Number.isInteger(data.androidApi) ? data.androidApi : null,
      deviceManufacturer: String(data.deviceManufacturer || "unknown").slice(0, 60),
      deviceModel: String(data.deviceModel || "unknown").slice(0, 80),
      uid,
      createdAt: FieldValue.serverTimestamp(),
      expiresAt: Timestamp.fromDate(new Date(Date.now() + 90 * 24 * 60 * 60 * 1000)),
      emailStatus: "pending"
    });
  });

  try {
    const port = Number(smtpPort.value());
    if (!smtpHost.value() || !Number.isInteger(port) || port < 1 || port > 65535 ||
        !smtpUser.value() || !smtpPassword.value() || !reportTo.value()) {
      throw new Error("Mail transport secrets are incomplete.");
    }
    const transporter = nodemailer.createTransport({
      host: smtpHost.value(),
      port,
      secure: port === 465,
      auth: { user: smtpUser.value(), pass: smtpPassword.value() },
      connectionTimeout: 10000,
      greetingTimeout: 10000,
      socketTimeout: 20000
    });
    await transporter.sendMail({
      from: smtpUser.value(),
      to: reportTo.value(),
      subject: "[Idraak] " + category + " diagnostic | " +
        String(data.deviceModel || "Unknown device").slice(0, 80),
      text: [
        "Idraak remote diagnostic report",
        "Category: " + category,
        "App: " + data.appId,
        "Version: " + String(data.appVersion || "unknown"),
        "Device: " + String(data.deviceManufacturer || "") + " " +
          String(data.deviceModel || ""),
        "Android API: " + String(data.androidApi || "unknown"),
        "Firebase report id: " + reportRef.id,
        "",
        report
      ].join("\n")
    });
    await reportRef.update({ emailStatus: "sent", emailedAt: FieldValue.serverTimestamp() });
    return { stored: true, emailStatus: "sent", reportId: reportRef.id };
  } catch (error) {
    await reportRef.update({
      emailStatus: "failed",
      emailError: String(error && error.message ? error.message : "mail_delivery_failed").slice(0, 200)
    });
    // The report is safely stored even if SMTP/Gmail is temporarily unavailable.
    return { stored: true, emailStatus: "failed", reportId: reportRef.id };
  }
});
