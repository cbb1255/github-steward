const byId = id => document.getElementById(id);
const statusNames = {
  COMPLETED: "已完成", NO_BASELINE: "暂无发布基线", FACTS_ONLY: "仅事实摘要", FAILED: "分析失败"
};
const compareNames = {
  identical: "无差异", ahead: "目标领先", behind: "目标落后", diverged: "提交历史分叉"
};
const evidenceNames = {
  COMPARE: "提交对比", TARGET_COMMIT: "目标提交", README: "README", RELEASE_NOTES: "发布说明",
  PATCH: "文件差异", SOURCE: "源文件", COMMIT: "提交详情", ISSUE: "Issue", PULL_REQUEST: "PR", ACTIONS: "Actions 运行"
};
const dateTime = new Intl.DateTimeFormat("zh-CN", {dateStyle: "medium", timeStyle: "short"});
const dateOnly = new Intl.DateTimeFormat("zh-CN", {dateStyle: "medium"});
const baseline = byId("baseline");
const target = byId("target");
const sessionKey = "steward-token";
const repositoryKey = "steward-current-repository";
const pageSize = 10;
const pendingJobs = new Map();
let repositories = [];
let selected;

function node(tag, value, className) {
  const item = document.createElement(tag);
  if (className) item.className = className;
  if (value !== undefined) item.textContent = value;
  return item;
}

function message(id, value, error = false) {
  const item = byId(id);
  item.textContent = value;
  item.hidden = !value;
  item.dataset.error = String(error);
}

async function request(path, body) {
  const headers = {};
  const token = sessionStorage.getItem(sessionKey);
  if (token) headers.Authorization = "Bearer " + token;
  const options = {headers};
  if (body !== undefined) {
    options.method = "POST";
    headers["Content-Type"] = "application/json";
    options.body = JSON.stringify(body);
  }
  let response;
  try {
    response = await fetch("/api" + path, options);
  } catch {
    throw new Error("请求未完成，请确认应用正在运行。");
  }
  if (response.status === 204) return null;
  const data = await response.json().catch(() => null);
  if (!response.ok) {
    if (response.status === 401 && data?.code === "LOGIN_REQUIRED") {
      sessionStorage.removeItem(sessionKey);
      sessionStorage.removeItem(repositoryKey);
      location.reload();
    }
    const retry = response.headers.get("Retry-After");
    throw new Error((data?.message || "请求失败，请重试。") + (retry ? " 请在 " + retry + " 秒后重试。" : ""));
  }
  if (data === null) throw new Error("应用返回了无法读取的数据。");
  return data;
}

function statusBadge(status) {
  const badge = node("span", statusNames[status] || status, "badge");
  badge.dataset.status = status;
  return badge;
}

function drawRepositories() {
  byId("repository-list").replaceChildren(...repositories.map(repo => {
    const item = node("li");
    const button = node("button", undefined, "list-button");
    button.type = "button";
    if (selected?.repo.id === repo.id) button.setAttribute("aria-current", "true");
    button.append(node("strong", repo.fullName), node("span", repo.defaultBranch, "small muted"));
    button.addEventListener("click", () => selectRepository(repo));
    item.append(button);
    return item;
  }));
  byId("repository-empty").hidden = repositories.length > 0;
}

function syncRunButton(view) {
  if (selected !== view) return;
  baseline.disabled = view.loadingReleases || !view.releaseData || view.analyzing;
  target.disabled = baseline.disabled;
  byId("force-refresh").disabled = baseline.disabled;
  byId("refresh-releases").disabled = view.loadingReleases || view.analyzing;
  byId("analysis-button").disabled = baseline.disabled;
  byId("analysis-button").textContent = view.analyzing ? "查询任务中…" : "生成报告";
}

function showRepository(view) {
  drawRepositories();
  byId("current-repository").textContent = view.repo.fullName;
  byId("current-branch").textContent = "默认分支 " + view.repo.defaultBranch;
}

async function loadReleases(view) {
  view.loadingReleases = true;
  syncRunButton(view);
  baseline.replaceChildren(new Option("正在读取发布…", ""));
  target.replaceChildren();
  try {
    const data = await request(view.path + "/releases");
    if (selected !== view) return;
    view.releaseData = data;
    Object.assign(view.repo, {defaultBranch: data.defaultBranch, fullName: data.fullName});
    showRepository(view);
    const choices = () => data.releases.map(release => new Option(
      release.tag + (release.prerelease ? " · 预发布" : " · 正式版") + " · " + dateOnly.format(new Date(release.publishedAt)),
      release.tag
    ));
    const auto = data.defaultTag ? "自动选择 · 预览 " + data.defaultTag + "（以生成时为准）" : "暂无发布基线";
    baseline.replaceChildren(new Option(auto, ""), ...choices());
    target.replaceChildren(new Option("默认分支 · " + data.defaultBranch, ""), ...choices());
    message("release-message", "");
  } catch (error) {
    if (selected !== view) return;
    view.releaseData = null;
    baseline.replaceChildren(new Option("读取发布失败", ""));
    message("release-message", error.message, true);
  } finally {
    view.loadingReleases = false;
    syncRunButton(view);
  }
}

async function updateWatch(view, enabled) {
  const input = byId("watch");
  const requestId = ++view.watchRequestId;
  input.disabled = true;
  try {
    const data = await request(view.path + "/watch", enabled === undefined ? undefined : {enabled});
    if (selected !== view || view.watchRequestId !== requestId) return;
    input.checked = data.enabled;
    message("watch-message", data.updateAvailable
      ? "默认分支有待确认的更新 " + data.seenSha.slice(0, 8) + " → " + data.headSha.slice(0, 8) +
        "。点击生成报告时会重新核对当前版本。"
      : "");
  } catch (error) {
    if (selected !== view || view.watchRequestId !== requestId) return;
    if (enabled !== undefined) input.checked = !enabled;
    message("watch-message", error.message, true);
  } finally {
    if (selected === view && view.watchRequestId === requestId) input.disabled = false;
  }
}

function drawHistory(view) {
  if (selected !== view) return;
  byId("history-list").replaceChildren(...view.history.map(run => {
    const item = node("li");
    const button = node("button", undefined, "list-button");
    button.type = "button";
    button.disabled = view.analyzing;
    if (view.run?.detail.id === run.id) button.setAttribute("aria-current", "true");
    const label = node("span");
    label.append(node("strong", run.baseTag || "无发布标签"),
      node("span", " · " + dateTime.format(new Date(run.createdAt)), "small muted"));
    button.append(label, statusBadge(run.status));
    button.addEventListener("click", () => loadRun(view, run.id));
    item.append(button);
    return item;
  }));
}

async function loadHistory(view, more = false) {
  const requestId = ++view.historyRequestId;
  const button = byId("more-history");
  button.disabled = true;
  message("history-message", "正在读取历史…");
  try {
    const cursor = more ? "&before=" + view.history.at(-1).id : "";
    const rows = await request(view.path + "/analyses?limit=" + (pageSize + 1) + cursor);
    if (selected !== view || view.historyRequestId !== requestId) return;
    view.history = (more ? view.history : []).concat(rows.slice(0, pageSize));
    button.hidden = rows.length <= pageSize;
    drawHistory(view);
    message("history-message", view.history.length ? "" : "还没有检查报告。");
    if (view.openLatest && view.history.length && !view.run && !view.analyzing && !view.readId) {
      await loadRun(view, view.history[0].id);
    }
  } catch (error) {
    if (selected === view && view.historyRequestId === requestId) message("history-message", error.message, true);
  } finally {
    if (selected === view && view.historyRequestId === requestId) button.disabled = false;
  }
}

function selectRepository(repo) {
  const view = {
    repo, path: "/repositories/" + repo.id, history: [], historyRequestId: 0, watchRequestId: 0,
    readId: 0, loadingReleases: true, analyzing: true, run: null, openLatest: true
  };
  selected = view;
  sessionStorage.setItem(repositoryKey, String(repo.id));
  showRepository(view);
  byId("empty-workspace").hidden = true;
  byId("repository-workspace").hidden = false;
  byId("report-panel").hidden = true;
  byId("history-list").replaceChildren();
  byId("more-history").hidden = true;
  byId("force-refresh").checked = false;
  byId("watch").checked = false;
  for (const id of ["analysis", "release", "watch", "open", "history"]) message(id + "-message", "");
  loadReleases(view);
  updateWatch(view);
  loadHistory(view);
  observeJob(view);
}

function showRun(view, detail) {
  if (detail.repositoryId !== view.repo.id) throw new Error("报告与当前仓库不匹配，请重新打开。");
  view.run = todoState(detail);
  drawRun(view);
  drawHistory(view);
  message("open-message", "");
  if (detail.report) loadTodos(view.run);
}

async function loadRun(view, id) {
  if (selected !== view || view.analyzing) return;
  const readId = ++view.readId;
  view.openLatest = false;
  view.run = null;
  byId("report-panel").hidden = true;
  message("open-message", "正在打开报告…");
  try {
    const detail = await request("/analyses/" + id);
    if (selected !== view || readId !== view.readId) return;
    showRun(view, detail);
  } catch (error) {
    if (selected === view && readId === view.readId) message("open-message", error.message, true);
  }
}

async function observeJob(view, submission) {
  const id = view.repo.id;
  const path = view.path + "/jobs";
  view.analyzing = true;
  syncRunButton(view);
  if (submission) {
    view.openLatest = false;
    view.readId++;
    view.run = null;
    byId("report-panel").hidden = true;
    message("open-message", "");
    drawHistory(view);
    pendingJobs.set(id, request(path, submission).finally(() => pendingJobs.delete(id)));
    message("analysis-message", "正在提交任务…");
  }
  try {
    let job = await (pendingJobs.get(id) || request(path));
    if (selected !== view || !job) return;
    const ongoing = job.status === "RUNNING";
    view.openLatest = false;
    while (job.status === "RUNNING") {
      message("analysis-message", "正在分析，可切换仓库，返回后查看结果。");
      await new Promise(resolve => setTimeout(resolve, 900));
      if (selected !== view) return;
      const current = await request(path);
      if (selected !== view) return;
      if (!current || current.id !== job.id) throw new Error("任务已变化，请重新打开仓库核对历史。");
      job = current;
    }
    if (job.detail) {
      showRun(view, job.detail);
      if (job.detail.defaultBranch && !job.detail.report?.targetTag && (submission || ongoing)) {
        view.repo.defaultBranch = job.detail.defaultBranch;
        showRepository(view);
      }
    }
    if (submission || ongoing) {
      loadHistory(view);
      updateWatch(view);
    }
    if (job.status === "FAILED") throw new Error(job.errorMessage || "分析任务未完成。");
    if (!job.detail) throw new Error("无法读取本次报告，请从历史中重新打开。");
    message("analysis-message", job.reused ? "版本与分析设置相同，已打开已有报告。" : "");
  } catch (error) {
    if (selected === view) message("analysis-message", error.message, true);
  } finally {
    view.analyzing = false;
    if (selected === view) {
      syncRunButton(view);
      drawHistory(view);
      if (view.openLatest && view.history.length && !view.run && !view.readId) loadRun(view, view.history[0].id);
    }
  }
}

function safeSource(value) {
  try {
    const url = new URL(value);
    if (url.protocol === "https:" && url.hostname === "github.com" && !url.username && !url.password && !url.port) {
      return url.href;
    }
  } catch {
    return null;
  }
  return null;
}

function refLinks(ids, allowed) {
  const container = node("span", undefined, "references");
  for (const id of ids || []) {
    if (!allowed.has(id)) continue;
    const link = node("a", id, "evidence-ref");
    link.href = "#evidence-" + id;
    container.append(link);
  }
  return container;
}

function reportList(id, items, allowed, empty) {
  byId(id).replaceChildren(...(items.length ? items.map(entry => {
    const item = node("li", entry.text);
    item.append(refLinks(entry.evidenceIds, allowed));
    if (entry.quote) item.append(node("blockquote", entry.quote, "small muted"));
    return item;
  }) : [node("li", empty, "small muted")]));
}

function describeCoverage(value) {
  if (!value) return null;
  const names = {COMPLETE: "完整", INCOMPLETE: "不完整", UNKNOWN: "未知"};
  const commits = value.returnedCommits + " / " + value.totalCommits + " · " + names[value.commits];
  const files = value.returnedFiles == null ? names[value.files]
    : value.returnedFiles + " 个 · " + names[value.files];
  return {commits, files};
}

function drawRun(view) {
  if (selected !== view || !view.run) return;
  const detail = view.run.detail;
  const artifact = detail.report;
  byId("report-panel").hidden = false;
  byId("report-date").textContent = dateTime.format(new Date(detail.createdAt));
  const badge = byId("report-status");
  badge.textContent = statusNames[detail.status] || detail.status;
  badge.dataset.status = detail.status;
  const coverage = describeCoverage(detail.coverageStatus);
  const facts = [
    ["发布基线", detail.baseTag || (detail.baselineStatus === "ABSENT" ? "暂无发布基线" : "未确定")],
    [artifact?.targetTag ? "目标标签" : "目标分支", artifact?.targetTag || detail.defaultBranch],
    ["基线 SHA", detail.baseSha, true],
    ["目标 SHA", detail.headSha, true],
    ["对比结果", compareNames[detail.compareStatus]],
    ["提交覆盖", coverage?.commits],
    ["文件覆盖", coverage?.files],
    ["模型可见提交", artifact?.modelCommits],
    ["模型可见文件", artifact?.modelFiles]
  ];
  const usage = artifact?.modelUsage;
  if (usage) {
    facts.push(["模型调用", usage.calls + " 次 · 重试 " + usage.retries + " 次"],
      ["模型耗时", usage.durationMillis + " ms"], ["输入 Token", usage.inputTokens], ["输出 Token", usage.outputTokens]);
  }
  byId("report-facts").replaceChildren(...facts.filter(([, value]) => value != null).map(([label, value, code]) => {
    const group = node("div");
    const definition = node("dd", code ? undefined : value);
    if (code) definition.append(node("code", value));
    group.append(node("dt", label), definition);
    return group;
  }));
  message("report-message", detail.errorMessage, detail.status === "FAILED");
  byId("report-sections").hidden = !artifact;
  if (!artifact) return;
  const evidence = new Set(artifact.evidence.map(item => item.id));
  reportList("confirmed-changes", artifact.confirmedChanges, evidence, "暂无已确认变化。");
  reportList("unknowns", artifact.unknowns, evidence, "暂无待确认事项。");
  byId("risk-section").hidden = !artifact.risks?.length;
  if (artifact.risks?.length) byId("risks").replaceChildren(...artifact.risks.map(risk => node("li", risk)));
  byId("draft").hidden = true;
  byId("draft").value = "";
  byId("evidence-list").replaceChildren(...artifact.evidence.map(item => {
    const row = node("li");
    row.id = "evidence-" + item.id;
    const sourceLabel = item.id + " · " + (evidenceNames[item.type] || item.type);
    const href = safeSource(item.url);
    if (href) {
      const link = node("a", sourceLabel, "evidence-source");
      link.href = href;
      link.target = "_blank";
      link.rel = "noopener noreferrer";
      row.append(link);
    } else {
      row.append(node("strong", sourceLabel));
    }
    if (item.ref) row.append(node("p", item.ref));
    if (item.capturedAt) row.append(node("p", "采集于 " + dateTime.format(new Date(item.capturedAt)) +
      (item.truncated ? " · 原文已截断" : "")));
    if (item.summary) row.append(node("p", item.summary));
    return row;
  }));
  message("todo-message", "");
  drawSuggestions(view.run);
}

byId("register-form").addEventListener("submit", async event => {
  event.preventDefault();
  const button = byId("register-button");
  if (button.disabled) return;
  const input = byId("repository-input");
  button.disabled = true;
  message("register-message", "");
  try {
    const repo = await request("/repositories", {input: input.value});
    const previous = repositories.findIndex(item => item.id === repo.id);
    if (previous < 0) repositories.push(repo);
    else repositories[previous] = repo;
    input.value = "";
    selectRepository(repo);
  } catch (error) {
    message("register-message", error.message, true);
  } finally {
    button.disabled = false;
  }
});

byId("refresh-releases").addEventListener("click", () => {
  if (selected && !selected.loadingReleases) {
    loadReleases(selected);
    updateWatch(selected);
  }
});

byId("more-history").addEventListener("click", () => loadHistory(selected, true));
byId("watch").addEventListener("change", event => updateWatch(selected, event.target.checked));

byId("analysis-form").addEventListener("submit", event => {
  event.preventDefault();
  const view = selected;
  if (!view?.releaseData || view.analyzing || view.loadingReleases || pendingJobs.has(view.repo.id)) return;
  const submission = {refresh: byId("force-refresh").checked};
  if (baseline.value) submission.baselineTag = baseline.value;
  if (target.value) submission.targetTag = target.value;
  observeJob(view, submission);
});

function draft(pr) {
  const detail = selected.run.detail;
  const report = detail.report;
  const lines = [pr ? "## 变更摘要" : "## 发布说明", "",
    "目标 " + (report.targetTag || detail.defaultBranch) + " · " + detail.headSha];
  if (detail.baseSha) lines.push("基线 " + detail.baseTag + " · " + detail.baseSha);
  lines.push("", ...report.confirmedChanges.map(change => "- " + change.text + (change.quote ? " — " + change.quote : "")));
  if (report.unknowns.length) lines.push("", "### 待确认", ...report.unknowns.map(item => "- " + item.text));
  if (pr) {
    if (report.risks?.length) lines.push("", "### 风险", ...report.risks.map(item => "- " + item));
    lines.push("", "### 验证清单", ...report.suggestions.map(item => "- [ ] " + item.text));
  }
  lines.push("", "### 证据");
  for (const item of report.evidence) {
    const url = safeSource(item.url);
    if (url) lines.push("- " + item.id + " " + url);
  }
  const output = byId("draft");
  output.value = lines.join("\n");
  output.hidden = false;
  output.focus();
  output.select();
}

byId("release-draft").addEventListener("click", () => draft(false));
byId("pr-draft").addEventListener("click", () => draft(true));
byId("account-form").addEventListener("submit", async event => {
  event.preventDefault();
  const buttons = event.currentTarget.querySelectorAll("button");
  if (buttons[0].disabled) return;
  buttons.forEach(button => button.disabled = true);
  try {
    const account = await request("/account/" + event.submitter.value, {
      username: byId("account-name").value, password: byId("account-password").value
    });
    sessionStorage.setItem(sessionKey, account.token);
    location.reload();
  } catch (error) {
    message("account-message", error.message, true);
    buttons.forEach(button => button.disabled = false);
  }
});

byId("logout").addEventListener("click", async () => {
  try {
    await request("/account/logout", {});
    sessionStorage.removeItem(sessionKey);
    sessionStorage.removeItem(repositoryKey);
    location.reload();
  } catch (error) {
    message("account-message", error.message, true);
  }
});

async function start() {
  try {
    const account = await request("/account");
    if (account.multiUser) {
      if (!account.username) {
        sessionStorage.removeItem(sessionKey);
        sessionStorage.removeItem(repositoryKey);
        byId("account-form").hidden = false;
        return;
      }
      byId("username").textContent = account.username;
      byId("profile").hidden = false;
    }
    byId("workspace").hidden = false;
    const incoming = await request("/repositories");
    const byRepo = new Map(incoming.map(repo => [repo.id, repo]));
    for (const repo of repositories) byRepo.set(repo.id, repo);
    repositories = [...byRepo.values()];
    const previous = sessionStorage.getItem(repositoryKey);
    if (repositories.length && !selected) selectRepository(repositories.find(repo => String(repo.id) === previous) || repositories[0]);
    else drawRepositories();
  } catch (error) {
    message("account-message", error.message, true);
  }
}

setupTodos();
start();
