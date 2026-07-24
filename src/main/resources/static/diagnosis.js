(() => {
    const diagnosisId = document.body.dataset.diagnosisId;
    if (!diagnosisId || !window.EventSource) {
        return;
    }

    const timeline = document.getElementById("progress-timeline");
    const statusText = document.getElementById("live-status-text");
    const feedbackMessage = document.getElementById("feedback-message");

    const appendProgress = (event) => {
        const data = JSON.parse(event.data);
        const item = document.createElement("li");
        item.dataset.sequence = data.sequenceNumber;
        item.innerHTML = `
            <span class="timeline-index">${data.sequenceNumber}</span>
            <div>
                <strong>${escapeHtml(data.eventType)}</strong>
                <p>${escapeHtml(data.payload?.message || data.eventType)}</p>
                <time>${escapeHtml(data.createdAt)}</time>
            </div>
        `;
        timeline?.appendChild(item);
        if (statusText && data.payload?.message) {
            statusText.textContent = data.payload.message;
        }
    };

    const source = new EventSource(`/api/v1/diagnoses/${diagnosisId}/events`);
    source.addEventListener("diagnosis-progress", appendProgress);

    document.querySelectorAll("[data-feedback]").forEach((button) => {
        button.addEventListener("click", async () => {
            const sessionId = getSessionId();
            const rating = button.dataset.feedback;
            const response = await fetch(`/api/v1/diagnoses/${diagnosisId}/feedback`, {
                method: "POST",
                headers: {"Content-Type": "application/json"},
                body: JSON.stringify({sessionId, rating})
            });
            feedbackMessage.textContent = response.ok ? "谢谢，反馈已保存。" : "反馈保存失败，请稍后再试。";
        });
    });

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
