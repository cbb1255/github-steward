// Share in-flight mutations when the same archived report is opened again.
const pendingTodos = new Map();

function todoState(detail) {
  return pendingTodos.get(detail.id) || {
    detail, path: "/analyses/" + detail.id + "/todos", saved: new Map(), selectedIds: new Set(),
    todosReady: false, saving: false, revision: 0
  };
}

async function loadTodos(run) {
  if (run.saving) return;
  const revision = ++run.revision;
  try {
    const todos = await request(run.path);
    if (selected?.run !== run || revision !== run.revision) return;
    run.saved = new Map(todos.map(todo => [todo.suggestionId, todo]));
    run.todosReady = true;
    drawSuggestions(run);
  } catch (error) {
    if (selected?.run === run && revision === run.revision) message("todo-message", error.message, true);
  }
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
    const saved = run.saved.get(item.id);
    const row = node("label", undefined, "suggestion");
    const checkbox = node("input");
    checkbox.type = "checkbox";
    checkbox.disabled = !!saved || !run.todosReady || run.saving;
    checkbox.checked = !!saved || run.selectedIds.has(item.id);
    checkbox.addEventListener("change", () => {
      if (checkbox.checked) run.selectedIds.add(item.id);
      else run.selectedIds.delete(item.id);
      syncTodoButton(run);
    });
    row.append(checkbox, node("span", item.text));
    const group = node("div");
    group.append(row);
    if (item.evidenceIds.length) group.append(refLinks(item.evidenceIds, allowed));
    if (saved) {
      const states = {OPEN: "已保存", DONE: "已完成", ARCHIVED: "已归档"};
      row.append(node("span", states[saved.status], "saved"));
      group.append(todoControls(run, saved));
    }
    return group;
  }) : [node("p", "暂无建议待办。", "small muted")]));
  syncTodoButton(run);
}

function todoControls(run, todo) {
  const controls = node("div", undefined, "actions todo-actions");
  const path = run.path + "/" + todo.id;
  function action(name, handler) {
    const button = node("button", name, "button secondary");
    button.type = "button";
    button.disabled = run.saving;
    button.addEventListener("click", handler);
    controls.append(button);
  }
  function update(name, status) {
    action(name, () => mutateTodos(run, path + "/status", {status}));
  }
  if (todo.status === "ARCHIVED") {
    update("恢复待办", "OPEN");
  } else {
    if (todo.status === "DONE") update("撤销完成", "OPEN");
    else update("完成", "DONE");
    update("归档", "ARCHIVED");
    if (todo.issueNumber) {
      const link = node("a", "#" + todo.issueNumber + (todo.issueState === "closed" ? " 已关闭" : " 开放中"), "evidence-source");
      link.href = new URL("/" + selected.repo.fullName + "/issues/" + todo.issueNumber, "https://github.com").href;
      link.target = "_blank";
      link.rel = "noopener noreferrer";
      controls.append(link);
      action("同步 Issue", () => mutateTodos(run, path + "/issue/link", {number: todo.issueNumber}));
    } else {
      action(todo.issueState ? "核对 Issue" : "转为 Issue", () => openIssue(run, path + "/issue", todo));
    }
  }
  return controls;
}

async function mutateTodos(run, path, body) {
  if (run.saving || selected.run !== run) return;
  run.saving = true;
  run.revision++;
  pendingTodos.set(run.detail.id, run);
  drawSuggestions(run);
  message("todo-message", "");
  try {
    const result = await request(path, body);
    for (const item of Array.isArray(result) ? result : [result]) {
      run.saved.set(item.suggestionId, item);
      run.selectedIds.delete(item.suggestionId);
    }
    if (selected?.run === run) message("todo-message", body.suggestionIds ? "已保存所选待办。" : "待办已更新。");
  } catch (error) {
    if (selected?.run === run) message("todo-message", error.message, true);
    run.todosReady = false;
  } finally {
    pendingTodos.delete(run.detail.id);
    run.saving = false;
    if (selected?.run === run) {
      drawSuggestions(run);
      if (!run.todosReady) loadTodos(run);
    }
  }
}

async function openIssue(run, path, todo) {
  try {
    const preview = await request(path);
    const dialog = byId("issue-dialog");
    if (selected?.run !== run || dialog.open) return;
    byId("issue-repo").textContent = preview.repository;
    byId("issue-subject").textContent = preview.title;
    byId("issue-body").textContent = preview.body;
    byId("issue-warning").textContent = todo.issueState
      ? "上次发布结果待核对。请在 GitHub 检查后关联已有 Issue，避免重复创建。"
      : "下方内容将公开展示，请核对仓库和内容。";
    byId("publish-issue").hidden = !!todo.issueState;
    const url = new URL("/" + preview.repository + "/issues/new", "https://github.com");
    url.searchParams.set("title", preview.title);
    url.searchParams.set("body", preview.body);
    byId("manual-issue").href = url.href;
    byId("publish-issue").onsubmit = event => {
      event.preventDefault();
      const token = byId("issue-token").value;
      byId("issue-token").value = "";
      dialog.close();
      mutateTodos(run, path, {preview, token, confirmed: true});
    };
    byId("link-issue").onsubmit = event => {
      event.preventDefault();
      const number = byId("issue-number").valueAsNumber;
      dialog.close();
      mutateTodos(run, path + "/link", {number});
    };
    dialog.showModal();
  } catch (error) {
    if (selected?.run === run) message("todo-message", error.message, true);
  }
}

function setupTodos() {
  byId("close-issue").addEventListener("click", () => byId("issue-dialog").close());
  byId("issue-dialog").addEventListener("close", () => {
    byId("issue-token").value = "";
    byId("issue-number").value = "";
  });
  byId("save-todos").addEventListener("click", () => {
    const run = selected?.run;
    if (run?.todosReady && run.selectedIds.size) {
      mutateTodos(run, run.path, {suggestionIds: Array.from(run.selectedIds)});
    }
  });
}
