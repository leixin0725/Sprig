// Markdown 只作为数据传递，调用入口固定在随包脚本中。
window.sprig = (() => {
    'use strict';
    const root = document.querySelector('main');
    const refreshSelection = window.installSelection(root);
    const latest = document.createElement('button');
    latest.id = 'latest';
    latest.textContent = '返回最新消息';
    latest.hidden = true;
    document.body.append(latest);
    let editor = null;
    let chat = false, following = false, lastQuery = '', matchIndex = -1;

    function atBottom() {
        return document.documentElement.scrollHeight - window.scrollY - innerHeight <= 24;
    }
    function bottom() {
        following = true;
        latest.hidden = true;
        window.scrollTo(0, document.documentElement.scrollHeight);
    }
    latest.addEventListener('click', bottom);
    window.addEventListener('scroll', () => {
        following = chat && atBottom();
        if (following) latest.hidden = true;
    });
    root.addEventListener('load', event => {
        if (event.target.tagName === 'IMG' && following) bottom();
    }, true);
    window.addEventListener('resize', () => {
        if (chat && following && innerHeight > 0) bottom();
    });
    document.addEventListener('dragover', e => e.preventDefault());
    document.addEventListener('drop', e => e.preventDefault());

    function decorate(item, copyIcon) {
        window.renderMath(item);
        item.querySelectorAll('pre > code').forEach(code => {
            const pre = code.parentNode;
            const copy = document.createElement('button');
            copy.title = '复制代码';
            copy.setAttribute('aria-label', copy.title);
            copy.className = 'copy-code glyph';
            copy.textContent = copyIcon;
            // 按钮必须放到代码节点外，避免污染原文复制。
            pre.append(copy);
            const tag = Array.from(code.classList).find(s => s.startsWith('language-'));
            if (!tag || item.classList.contains('streaming') || !window.hljs) return;
            const language = tag.slice(9);
            if (hljs.getLanguage(language)) {
                code.innerHTML = hljs.highlight(code.textContent, {language}).value;
            }
        });
        item.querySelectorAll('input[type=checkbox]').forEach(box => {
            if (box.checked) box.closest('li').classList.add('done');
        });
        // 文档中的表格本身可能是顶层节点，聊天中的表格则嵌套在消息里。
        if (item.matches('table')) {
            const wrapper = document.createElement('div');
            wrapper.className = 'table-wrap';
            wrapper.append(item);
            return wrapper;
        }
        item.querySelectorAll('table').forEach(table => {
            const wrapper = document.createElement('div');
            wrapper.className = 'table-wrap';
            table.replaceWith(wrapper);
            wrapper.append(table);
        });
        return item;
    }

    function update(html, force, isChat, copyIcon) {
        chat = isChat;
        const follow = chat && (force || following || !root.childElementCount);
        const oldTop = scrollY;
        const template = document.createElement('template');
        template.innerHTML = html;
        const items = Array.from(template.content.children);
        // 保留不变的消息节点，避免用户选区和折叠状态在流式更新时丢失。
        items.forEach((item, index) => {
            const previous = root.children[index];
            const source = item.outerHTML;
            if (previous && previous.originalHtml === source) return;
            item = decorate(item, copyIcon);
            item.originalHtml = source;
            if (previous) {
                if (item.id && item.id === previous.id) {
                    const old = previous.querySelectorAll('details');
                    item.querySelectorAll('details').forEach((next, i) => {
                        if (old[i] && old[i].querySelector('summary').textContent === next.querySelector('summary').textContent) {
                            next.open = old[i].open;
                        }
                    });
                }
                previous.replaceWith(item);
            } else root.append(item);
        });
        while (root.childElementCount > items.length) root.lastElementChild.remove();
        if (editor && !editor.box.isConnected) {
            const article = document.getElementById(editor.id);
            if (article) attachEditor(article);
            else editor = null;
        }
        refreshSelection();
        if (follow && !editor) bottom();
        else {
            window.scrollTo(0, oldTop);
            latest.hidden = !chat || atBottom();
        }
    }

    function find(query) {
        const selection = window.getSelection();
        selection.removeAllRanges();
        if (!query) {
            lastQuery = '';
            return;
        }
        // 代码高亮和行内格式会切开文本节点，先在块内查找，再还原 DOM 选区。
        const walker = document.createTreeWalker(root, NodeFilter.SHOW_TEXT);
        const blocks = new Map();
        const selector = 'p,pre,h1,h2,h3,h4,h5,h6,td,th,li,summary,section,article,div,main';
        let node;
        while ((node = walker.nextNode())) {
            if (!node.length || node.parentElement.closest('button,.math-output')) continue;
            const parent = node.parentElement.closest(selector);
            if (!blocks.has(parent)) blocks.set(parent, {text:'', parts:[]});
            const block = blocks.get(parent);
            block.parts.push({node, start:block.text.length});
            block.text += node.data;
        }

        const matches = [];
        const literal = new RegExp(query.replace(/[.*+?^$()|[\]\\]/g, '\\$&'), 'gi');
        for (const block of blocks.values()) {
            let match;
            while ((match = literal.exec(block.text))) {
                matches.push({block, start:match.index, end:literal.lastIndex});
            }
        }
        if (!matches.length) return;
        matchIndex = (query === lastQuery ? matchIndex + 1 : 0) % matches.length;
        lastQuery = query;
        const match = matches[matchIndex];
        const parts = match.block.parts;
        const first = parts.find(p => p.start + p.node.length > match.start);
        const last = parts.find(p => p.start + p.node.length >= match.end);
        for (let parent = first.node.parentElement; parent; parent = parent.parentElement) {
            if (parent.tagName === 'DETAILS') parent.open = true;
        }
        const range = document.createRange();
        const startFormula = first.node.parentElement.closest('.sprig-math');
        const endFormula = last.node.parentElement.closest('.sprig-math');
        if (startFormula) range.setStartBefore(startFormula);
        else range.setStart(first.node, match.start - first.start);
        if (endFormula) range.setEndAfter(endFormula);
        else range.setEnd(last.node, match.end - last.start);
        selection.addRange(range);
        window.scrollBy(0, range.getBoundingClientRect().top - innerHeight / 2);
    }
    function attachEditor(article) {
        article.classList.add('editing');
        article.append(editor.box);
    }

    function edit(id, raw) {
        if (editor) {
            editor.input.focus();
            return true;
        }
        const article = document.getElementById(id);
        if (!article || !article.matches('article.message.user')) return false;
        const box = document.createElement('section');
        box.className = 'message-editor';
        const input = document.createElement('textarea');
        input.value = raw;
        input.rows = Math.min(12, Math.max(3, raw.split('\n').length));
        input.setAttribute('aria-label', '编辑原提问');
        const cancel = document.createElement('button');
        cancel.textContent = '取消';
        cancel.dataset.editor = 'cancel';
        const submit = document.createElement('button');
        submit.textContent = '建枝并发送';
        submit.dataset.editor = 'submit';
        submit.disabled = !raw.trim();
        input.addEventListener('input', () => { submit.disabled = !input.value.trim(); });
        box.append(input, cancel, submit);
        editor = {id, box, input};
        attachEditor(article);
        following = false;
        input.focus();
        return true;
    }

    function finishEdit(submit) {
        if (!editor || (submit && !editor.input.value.trim())) return null;
        const text = editor.input.value;
        editor.box.parentElement.classList.remove('editing');
        editor.box.remove();
        editor = null;
        return text;
    }
    return {update, find, edit, finishEdit, get editing() { return editor !== null; }};
})();
