import http from "k6/http";
import { check, sleep } from "k6";
import { Counter } from "k6/metrics";
import exec from "k6/execution";

export const options = {
  scenarios: {
    normal_webhook: {
      executor: "constant-vus",
      vus: Number(__ENV.OPSPILOT_K6_VUS || 1000),
      duration: __ENV.OPSPILOT_K6_DURATION || "60s",
      gracefulStop: "10s",
    },
  },
  thresholds: {
    http_req_failed: ["rate<0.01"],
    http_req_duration: ["p(95)<100"],
    webhook_accepted: ["count>0"],
  },
};

const baseUrl = (__ENV.OPSPILOT_BASE_URL || "http://localhost:8080").replace(/\/$/, "");
const token = __ENV.OPSPILOT_WEBHOOK_TOKEN || "";
const runId = __ENV.OPSPILOT_RUN_ID || `normal-${Date.now()}`;

const accepted = new Counter("webhook_accepted");

export default function () {
  const jitterSeconds = Number(__ENV.OPSPILOT_K6_JITTER_SECONDS || 0);
  if (jitterSeconds > 0) {
    sleep(Math.random() * jitterSeconds);
  }
  const sequence = `${exec.vu.idInTest}-${exec.scenario.iterationInTest}`;
  const payload = {
    service: "checkout",
    environment: "load",
    rule: "HighLatency",
    labels: {
      severity: "warning",
      cluster: "local",
      namespace: "load-test",
      zone: `${runId}-${sequence}`,
    },
  };
  const headers = {
    "Content-Type": "application/json",
  };
  if (token) {
    headers.Authorization = `Bearer ${token}`;
  }

  const response = http.post(`${baseUrl}/api/v1/alerts/webhook`, JSON.stringify(payload), { headers });
  const ok = check(response, {
    "accepted with alert id": (res) => {
      if (res.status !== 202) {
        return false;
      }
      const body = res.json();
      return body.code === "SUCCESS" && Number.isFinite(Number(body.data?.alertId));
    },
  });
  if (ok) {
    accepted.add(1);
  }
  sleep(Number(__ENV.OPSPILOT_K6_SLEEP_SECONDS || 0));
}
