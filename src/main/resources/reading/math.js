(() => {
    'use strict';

    window.renderMath = item => {
        const formulas = item.matches('.sprig-math') ? [item] : item.querySelectorAll('.sprig-math');
        formulas.forEach(formula => {
            if (formula.childElementCount) return;
            const source = formula.textContent;
            const delimiters = source.startsWith('$$') || source.startsWith('\\') ? 2 : 1;
            const tex = source.slice(delimiters, -delimiters);
            if (!tex.trim()) return;

            const output = document.createElement('span');
            output.className = 'math-output';
            try {
                katex.render(tex, output, {
                    displayMode: formula.classList.contains('display'),
                    output: 'html',
                    throwOnError: true,
                    trust: false,
                    maxSize: 50,
                    maxExpand: 1000
                });
            } catch (error) {
                // 流式输出或不支持的 TeX 保持原文可读，不能中断后续消息的渲染。
                formula.title = error.message;
                return;
            }
            const original = document.createElement('span');
            original.className = 'math-source';
            original.hidden = true;
            original.textContent = source;
            formula.replaceChildren(original, output);
        });
    };
})();
