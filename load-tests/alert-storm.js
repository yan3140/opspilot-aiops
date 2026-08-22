import http from "k6/http";
import { check, sleep } from "k6";
import { Counter, Rate } from "k6/metrics";

export const options = {
  scenarios: {
    alert_storm: {
      executor: "shared-iterations",
      vus: Number(__ENV.OPSPILOT_K6_VUS || 1000),
      iterations: Number(__ENV.OPSPILOT_K6_ITERATIONS || 10000),
      maxDuration: __ENV.OPSPILOT_K6_MAX_DURATION || "2m",
    },
  },
  thresholds: {
    http_req_failed: ["rate<0.01"],
    http_req_duration: ["p(95)<100"],
    storm_suppression_rate: ["rate>0.90"],
    storm_requests_checked: [`count>=${Number(__ENV.OPSPILOT_K6_ITERATIONS || 10000)}`],
  },
};

const baseUrl = (__ENV.OPSPILOT_BASE_URL || "http://localhost:8080").replace(/\/$/, "");
const token = __ENV.OPSPILOT_WEBHOOK_TOKEN || "";
const runId = __ENV.OPSPILOT_RUN_ID || `storm-${Date.now()}`;

const checkedRequests = new Counter("storm_requests_checked");
const unexpectedAccepted = new Counter("storm_unexpected_accepted");
const duplicateRecoveries = new Counter("storm_duplicate_recoveries");
const suppressionRate = new Rate("storm_suppression_rate");

export function setup() {
  const response = http.post(`${baseUrl}/api/v1/alerts/webhook`, JSON.stringify(buildPayload()), { headers: requestHeaders() });
  if (response.status !== 202) {
    throw new Error(`seed request failed: status=${response.status} body=${response.body}`);
  }
  return {
    seedAlertId: String(response.json("data.alertId")),
  };
}

export default function (data) {
  const jitterSeconds = Number(__ENV.OPSPILOT_K6_JITTER_SECONDS || 0);
  if (jitterSeconds > 0) {
    sleep(Math.random() * jitterSeconds);
  }
  const response = http.post(`${baseUrl}/api/v1/alerts/webhook`, JSON.stringify(buildPayload()), { headers: requestHeaders() });
  const accepted = check(response, {
    "accepted or recovered duplicate": (res) => {
      if (res.status !== 202) {
        return false;
      }
      const body = res.json();
      return body.code === "SUCCESS" && Number.isFinite(Number(body.data?.alertId));
    },
  });

  if (accepted) {
    checkedRequests.add(1);
    const alertId = String(response.json("data.alertId"));
    if (alertId === data.seedAlertId) {
      duplicateRecoveries.add(1);
      suppressionRate.add(true);
    } else {
      unexpectedAccepted.add(1);
      suppressionRate.add(false);
    }
  } else {
    suppressionRate.add(false);
  }
  sleep(Number(__ENV.OPSPILOT_K6_SLEEP_SECONDS || 0));
}

function buildPayload() {
  return {
    service: "checkout",
    environment: "load",
    rule: "HighLatency",
    labels: {
      severity: "warning",
      cluster: "local",
      namespace: "load-test",
      zone: `storm-${runId}`,
    },
  };
}

function requestHeaders() {
  const headers = {
    "Content-Type": "application/json",
  };
  if (token) {
    headers.Authorization = `Bearer ${token}`;
  }
  return headers;
}
