(() => {
    const diagnosisId = document.body.dataset.diagnosisId;
    if (!diagnosisId) {
        return;
    }

    const timeline = document.getElementById("progress-timeline");
    const statusText = document.getElementById("live-status-text");
    const feedbackMessage = document.getElementById("feedback-message");
    const feedbackComment = document.getElementById("feedback-comment");

    if (window.EventSource && timeline) {
        const source = new EventSource(`/api/v1/diagnoses/${diagnosisId}/events`);
        source.addEventListener("diagnosis-progress", appendProgress);
    }

    document.querySelectorAll("[data-evidence-target]").forEach((link) => {
        link.addEventListener("click", () => {
            window.setTimeout(() => highlightEvidence(link.dataset.evidenceTarget), 40);
        });
    });

    document.querySelectorAll("[data-feedback]").forEach((button) => {
        button.addEventListener("click", async () => {
            const sessionId = getSessionId();
            const rating = button.dataset.feedback;
            const comment = feedbackComment?.value?.trim() || null;
            const response = await fetch(`/api/v1/diagnoses/${diagnosisId}/feedback`, {
                method: "POST",
                headers: {"Content-Type": "application/json"},
                body: JSON.stringify({sessionId, rating, comment})
            });
            feedbackMessage.textContent = response.ok ? "谢谢，反馈已保存。" : "反馈保存失败，请稍后再试。";
            feedbackMessage.classList.toggle("error", !response.ok);
        });
    });

    function appendProgress(event) {
        const data = JSON.parse(event.data);
        const item = document.createElement("li");
        item.className = "is-new";
        item.dataset.sequence = data.sequenceNumber;
        item.innerHTML = `
            <span></span>
            <div>
                <strong>${escapeHtml(data.eventType)}</strong>
                <p>${escapeHtml(data.payload?.message || data.eventType)}</p>
                <time>${escapeHtml(data.createdAt)}</time>
            </div>
        `;
        timeline.appendChild(item);
        if (statusText && data.payload?.message) {
            statusText.textContent = data.payload.message;
        }
        window.setTimeout(() => item.classList.remove("is-new"), 1400);
    }

    function highlightEvidence(target) {
        const evidence = document.getElementById(`evidence-${target}`);
        if (!evidence) {
            return;
        }
        evidence.classList.add("highlight-evidence");
        evidence.scrollIntoView({behavior: "smooth", block: "center"});
        window.setTimeout(() => evidence.classList.remove("highlight-evidence"), 1400);
    }

    function getSessionId() {
        const key = "opspilot.feedback.session";
        const existing = localStorage.getItem(key);
        if (existing) {
            return existing;
        }
        const created = crypto.randomUUID();
        localStorage.setItem(key, created);
        return created;
    }

    function escapeHtml(value) {
        return String(value ?? "")
            .replaceAll("&", "&amp;")
            .replaceAll("<", "&lt;")
            .replaceAll(">", "&gt;")
            .replaceAll("\"", "&quot;")
            .replaceAll("'", "&#039;");
    }
})();
