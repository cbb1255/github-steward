const byId = id => document.getElementById(id);
const statusNames = {
  COMPLETED: "已完成", NO_BASELINE: "暂无发布基线", FACTS_ONLY: "仅事实摘要", FAILED: "分析失败"
};
const compareNames = {
  identical: "无差异", ahead: "目标领先", behind: "目标落后", diverged: "提交历史分叉"
};
const evidenceNames = {COMPARE: "提交对比", TARGET_COMMIT: "目标提交", README: "README", RELEASE_NOTES: "发布说明"};
const dateTime = new Intl.DateTimeFormat("zh-CN", {dateStyle: "medium", timeStyle: "short"});
const dateOnly = new Intl.DateTimeFormat("zh-CN", {dateStyle: "medium"});

const baseline = byId("baseline");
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
  item.textContent = value || "";
  item.hidden = !value;
  item.dataset.error = String(error);
}

async function request(path, body) {
  const options = body === undefined ? {} : {
    method: "POST", headers: {"Content-Type": "application/json"}, body: JSON.stringify(body)
  };
  let response;
  try {
    response = await fetch("/api" + path, options);
  } catch {
    throw new Error("请求未完成，请确认本地应用正在运行。");
  }
  const data = await response.json().catch(() => null);
  if (!response.ok) {
    const error = new Error(data?.message || "请求失败，请重试。");
    error.runId = data?.runId;
    throw error;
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
  byId("refresh-releases").disabled = view.loadingReleases || view.analyzing;
  byId("analysis-button").disabled = baseline.disabled;
  byId("analysis-button").textContent = view.analyzing ? "正在生成…" : "生成报告";
}

async function loadReleases(view) {
  view.loadingReleases = true;
  syncRunButton(view);
  baseline.replaceChildren(new Option("正在读取发布…", ""));
  try {
    const data = await request("/repositories/" + view.repo.id + "/releases");
    if (selected !== view) return;
    view.releaseData = data;
    const choices = data.releases.map(release => new Option(
      release.tag + (release.prerelease ? " · 预发布" : " · 正式版") + " · " + dateOnly.format(new Date(release.publishedAt)),
      release.tag
    ));
    const auto = data.defaultTag ? "自动选择 · " + data.defaultTag : "暂无发布基线";
    baseline.replaceChildren(new Option(auto, ""), ...choices);
    message("analysis-message", "");
  } catch (error) {
    if (selected !== view) return;
    view.releaseData = null;
    baseline.replaceChildren(new Option("读取发布失败", ""));
    message("analysis-message", error.message, true);
  } finally {
    view.loadingReleases = false;
    syncRunButton(view);
  }
}

function drawHistory(view) {
  if (selected !== view) return;
  byId("history-list").replaceChildren(...view.history.map(run => {
    const item = node("li");
    const button = node("button", undefined, "list-button");
    button.type = "button";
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

async function loadHistory(view, openLatest = false) {
  const requestId = ++view.historyRequestId;
  message("history-message", "正在读取历史…");
  try {
    const runs = await request("/repositories/" + view.repo.id + "/analyses");
    if (selected !== view || view.historyRequestId !== requestId) return;
    view.history = runs;
    drawHistory(view);
    message("history-message", runs.length ? "" : "还没有检查报告。");
    if (openLatest && runs.length && !view.run && !view.analyzing && !view.readId) {
      await loadRun(view, runs[0].id);
    }
  } catch (error) {
    if (selected === view && view.historyRequestId === requestId) {
      message("history-message", error.message, true);
    }
  }
}

function selectRepository(repo) {
  const view = {repo, history: [], historyRequestId: 0, readId: 0, loadingReleases: true, analyzing: false, run: null};
  selected = view;
  drawRepositories();
  byId("empty-workspace").hidden = true;
  byId("repository-workspace").hidden = false;
  byId("current-repository").textContent = repo.fullName;
  byId("current-branch").textContent = "默认分支 " + repo.defaultBranch;
  byId("report-panel").hidden = true;
  byId("history-list").replaceChildren();
  message("analysis-message", "");
  loadReleases(view);
  loadHistory(view, true);
}

async function loadRun(view, id) {
  if (selected !== view) return;
  const readId = ++view.readId;
  message("history-message", "正在打开报告…");
  try {
    const detail = await request("/analyses/" + id);
    if (selected !== view || readId !== view.readId) return;
    view.run = {
      detail, saved: new Set(), selectedIds: new Set(), todosReady: false, saving: false
    };
    drawRun(view);
    drawHistory(view);
    message("history-message", "");
    if (detail.report) await loadTodos(view, view.run);
  } catch (error) {
    if (selected === view && readId === view.readId) message("history-message", error.message, true);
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
    ["目标分支", detail.defaultBranch],
    ["基线 SHA", detail.baseSha, true],
    ["目标 SHA", detail.headSha, true],
    ["对比结果", compareNames[detail.compareStatus]],
    ["提交覆盖", coverage?.commits],
    ["文件覆盖", coverage?.files]
  ];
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
    if (item.summary) row.append(node("p", item.summary));
    return row;
  }));
  message("todo-message", "");
  drawSuggestions(view.run);
}

function syncTodoButton(run) {
  const button = byId("save-todos");
  button.disabled = !run.todosReady || run.saving || run.selectedIds.size === 0;
  button.textContent = run.saving ? "正在保存…" : "保存所选待办";
}

function drawSuggestions(run) {
  const items = run.detail.report.suggestions;
  const allowed = new Set(run.detail.report.evidence.map(item => item.id));
  byId("suggestions").replaceChildren(...(items.length ? items.map(item => {
    const saved = run.saved.has(item.id);
    const row = node("label", undefined, "suggestion");
    const checkbox = node("input");
    checkbox.type = "checkbox";
    checkbox.disabled = saved || !run.todosReady || run.saving;
    checkbox.checked = saved || run.selectedIds.has(item.id);
    checkbox.addEventListener("change", () => {
      if (checkbox.checked) run.selectedIds.add(item.id);
      else run.selectedIds.delete(item.id);
      syncTodoButton(run);
    });
    row.append(checkbox, node("span", item.text));
    if (saved) row.append(node("span", "已保存", "saved"));
    const group = node("div");
    group.append(row);
    if (item.evidenceIds.length) group.append(refLinks(item.evidenceIds, allowed));
    return group;
  }) : [node("p", "暂无建议待办。", "small muted")]));
  syncTodoButton(run);
}

async function loadTodos(view, run) {
  try {
    const todos = await request("/analyses/" + run.detail.id + "/todos");
    if (selected !== view || view.run !== run) return;
    run.saved = new Set(todos.map(todo => todo.suggestionId));
    run.todosReady = true;
    drawSuggestions(run);
  } catch (error) {
    if (selected === view && view.run === run) message("todo-message", error.message, true);
  }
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
  if (selected && !selected.loadingReleases) loadReleases(selected);
});

byId("analysis-form").addEventListener("submit", async event => {
  event.preventDefault();
  const view = selected;
  if (!view?.releaseData || view.analyzing) return;
  const requestedTag = baseline.value;
  view.analyzing = true;
  syncRunButton(view);
  message("analysis-message", "正在读取 GitHub 并生成报告…");
  try {
    const result = await request("/repositories/" + view.repo.id + "/analyses",
      requestedTag ? {baselineTag: requestedTag} : {});
    if (selected !== view) return;
    message("analysis-message", "");
    await Promise.all([loadRun(view, result.id), loadHistory(view)]);
  } catch (error) {
    if (selected !== view) return;
    if (error.runId) await Promise.all([loadRun(view, error.runId), loadHistory(view)]);
    if (selected === view) message("analysis-message", error.message, true);
  } finally {
    view.analyzing = false;
    syncRunButton(view);
  }
});

byId("save-todos").addEventListener("click", async () => {
  const view = selected;
  const run = view?.run;
  if (!run?.todosReady || run.saving || !run.selectedIds.size) return;
  run.saving = true;
  drawSuggestions(run);
  message("todo-message", "");
  try {
    const saved = await request("/analyses/" + run.detail.id + "/todos",
      {suggestionIds: Array.from(run.selectedIds)});
    if (selected !== view || view.run !== run) return;
    for (const todo of saved) run.saved.add(todo.suggestionId);
    run.selectedIds.clear();
    message("todo-message", "已保存所选待办。");
  } catch (error) {
    if (selected === view && view.run === run) message("todo-message", error.message, true);
  } finally {
    run.saving = false;
    if (selected === view && view.run === run) drawSuggestions(run);
  }
});

async function start() {
  try {
    repositories = await request("/repositories");
    if (repositories.length && !selected) selectRepository(repositories[0]);
    else drawRepositories();
  } catch (error) {
    message("register-message", error.message, true);
  }
}

start();
