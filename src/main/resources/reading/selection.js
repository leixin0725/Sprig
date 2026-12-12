// WebKit 的块级选区会填充段间距和页边。保留原生 Range，仅替换背景绘制。
window.installSelection = root => {
    'use strict';
    const layer = document.createElement('div');
    layer.id = 'selection-layer';
    layer.setAttribute('aria-hidden', 'true');
    document.body.append(layer);
    root.classList.add('precise-selection');
    let pending = false;

    function selectedRange() {
        const selection = getSelection();
        if (!selection.rangeCount || selection.isCollapsed || document.activeElement.matches('textarea')) return;
        const range = selection.getRangeAt(0);
        if (range.intersectsNode(root)) return range;
    }

    function paint() {
        pending = false;
        layer.replaceChildren();
        const selection = selectedRange();
        if (!selection) return;
        const fragment = document.createDocumentFragment();
        const range = document.createRange();
        const common = selection.commonAncestorContainer;
        const scope = !root.contains(common) ? root : common.parentElement && common.nodeType === Node.TEXT_NODE
            ? common.parentElement : common;
        const walker = document.createTreeWalker(scope, NodeFilter.SHOW_TEXT);
        let node;
        while ((node = walker.nextNode())) {
            if (!selection.intersectsNode(node) || !node.length) continue;
            const parent = node.parentElement;
            if (parent.closest('button,textarea,.math-source')) continue;
            if (!node.data.trim() && !parent.closest('pre') && !node.previousSibling) continue;
            range.selectNodeContents(node);
            if (node === selection.startContainer) range.setStart(node, selection.startOffset);
            if (node === selection.endContainer) range.setEnd(node, selection.endOffset);
            if (range.collapsed) continue;
            const emoji = parent.closest('.sprig-emoji');
            const clip = parent.closest('.table-wrap,.sprig-math.display')?.getBoundingClientRect();
            for (const rect of (emoji || range).getClientRects()) {
                const left = Math.max(rect.left, clip?.left ?? 0);
                const right = Math.min(rect.right, clip?.right ?? innerWidth);
                if (rect.bottom <= 0 || rect.top >= innerHeight || right <= left || !rect.height) continue;
                const mark = document.createElement('i');
                mark.style.cssText = `left:${left}px;top:${rect.top}px;width:${right-left}px;height:${rect.height}px`;
                fragment.append(mark);
            }
        }
        layer.append(fragment);
    }

    function refresh() {
        if (pending || (!layer.childElementCount && !selectedRange())) return;
        pending = true;
        requestAnimationFrame(paint);
    }

    // 公式按整项复制，防止把排版用的上下标、分式和隐藏源码复制两遍。
    document.addEventListener('copy', event => {
        const selected = selectedRange();
        if (!selected || !event.clipboardData) return;
        const range = selected.cloneRange();
        for (const formula of root.querySelectorAll('.sprig-math')) {
            if (formula.contains(range.startContainer)) range.setStartBefore(formula);
            if (formula.contains(range.endContainer)) range.setEndAfter(formula);
        }
        const copy = document.createElement('div');
        copy.append(range.cloneContents());
        if (!copy.querySelector('.math-source,.sprig-emoji')) return;
        copy.querySelectorAll('.math-output,button').forEach(el => el.remove());
        copy.querySelectorAll('.math-source').forEach(el => el.hidden = false);
        copy.style.cssText = 'position:fixed;left:-200vw;top:0;pointer-events:none';
        document.body.append(copy);
        event.clipboardData.setData('text/plain', copy.innerText);
        copy.remove();
        event.preventDefault();
    });
    document.addEventListener('selectionchange', refresh);
    document.addEventListener('scroll', refresh, true);
    window.addEventListener('resize', refresh);
    new ResizeObserver(refresh).observe(root);
    return refresh;
};
