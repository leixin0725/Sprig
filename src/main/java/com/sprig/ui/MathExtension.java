package com.sprig.ui;

import org.commonmark.node.CustomNode;
import org.commonmark.node.Node;
import org.commonmark.node.CustomBlock;
import org.commonmark.node.Text;
import org.commonmark.parser.Parser;
import org.commonmark.parser.SourceLine;
import org.commonmark.parser.beta.InlineContentParser;
import org.commonmark.parser.beta.InlineContentParserFactory;
import org.commonmark.parser.beta.InlineParserState;
import org.commonmark.parser.beta.ParsedInline;
import org.commonmark.parser.beta.Scanner;
import org.commonmark.parser.block.AbstractBlockParser;
import org.commonmark.parser.block.BlockContinue;
import org.commonmark.parser.block.BlockStart;
import org.commonmark.parser.block.MatchedBlockParser;
import org.commonmark.parser.block.ParserState;
import org.commonmark.renderer.NodeRenderer;
import org.commonmark.renderer.html.HtmlRenderer;
import org.commonmark.renderer.html.HtmlWriter;

import java.util.Map;
import java.util.Set;

/** 在 Markdown 转义和强调语法消费 TeX 字符前，将公式保留为独立的原文节点。 */
final class MathExtension implements Parser.ParserExtension, HtmlRenderer.HtmlRendererExtension {
    @Override
    public void extend(Parser.Builder builder) {
        builder.customBlockParserFactory(DisplayBlock::start);
        builder.customInlineContentParserFactory(new FormulaParser());
    }

    @Override
    public void extend(HtmlRenderer.Builder builder) {
        builder.nodeRendererFactory(context -> new FormulaRenderer(context.getWriter()));
    }

    private static final class Formula extends CustomNode {
        private final String source;
        private final boolean display;

        private Formula(String source, boolean display) {
            this.source = source;
            this.display = display;
        }
    }

    private static final class FormulaBlock extends CustomBlock { }

    // 独占一行的分隔符需要先于列表语法处理，防止续行的 + 和 - 被识别为列表项。
    private static final class DisplayBlock extends AbstractBlockParser {
        private final FormulaBlock block = new FormulaBlock();
        private final StringBuilder source = new StringBuilder();
        private final String close;
        private boolean closed;

        private DisplayBlock(String open) {
            close = open.equals("$$") ? "$$" : "\\]";
        }

        private static BlockStart start(ParserState state, MatchedBlockParser matched) {
            if (state.getIndent() >= 4 || state.isBlank()) return BlockStart.none();
            int index = state.getNextNonSpaceIndex();
            CharSequence line = state.getLine().getContent();
            if (line.charAt(index) != '$' && line.charAt(index) != '\\') return BlockStart.none();
            String open = line.subSequence(index, line.length()).toString().stripTrailing();
            if (!open.equals("$$") && !open.equals("\\[")) return BlockStart.none();
            return BlockStart.of(new DisplayBlock(open)).atIndex(index);
        }

        @Override
        public FormulaBlock getBlock() {
            return block;
        }

        @Override
        public BlockContinue tryContinue(ParserState state) {
            if (closed || state.isBlank()) return BlockContinue.none();
            return BlockContinue.atIndex(state.getIndex());
        }

        @Override
        public void addLine(SourceLine line) {
            String text = line.getContent().toString().stripTrailing();
            if (!source.isEmpty()) {
                source.append('\n');
                closed = text.endsWith(close);
            }
            source.append(text);
        }

        @Override
        public void closeBlock() {
            String text = source.toString();
            block.appendChild(closed ? new Formula(text, true) : new Text(text));
        }
    }

    private static final class FormulaParser implements InlineContentParserFactory {
        @Override
        public Set<Character> getTriggerCharacters() {
            return Set.of('$', '\\');
        }

        @Override
        public InlineContentParser create() {
            return this::parse;
        }

        private ParsedInline parse(InlineParserState state) {
            Scanner scanner = state.scanner();
            var start = scanner.position();
            String close = delimiter(scanner);
            if (close == null) return ParsedInline.none();
            var afterOpen = scanner.position();
            boolean display = close.equals("$$") || close.equals("\\]");
            while (scanner.hasNext()) {
                if (!display && scanner.peek() == '\n') break;
                int previous = scanner.peekPreviousCodePoint();
                if (scanner.next(close)) {
                    // 单美元符号两侧的价格文本（如 $5 到 $10）不能被连成一个公式。
                    if (close.equals("$") && (Character.isWhitespace(previous)
                            || Character.isDigit(scanner.peek()) || scanner.peek() == '$')) break;
                    String source = scanner.getSource(start, scanner.position()).getContent();
                    return ParsedInline.of(new Formula(source, display), scanner.position());
                }
                if (scanner.next('\\') && !scanner.hasNext()) break;
                scanner.next();
            }
            if (close.startsWith("\\")) {
                String open = scanner.getSource(start, afterOpen).getContent();
                return ParsedInline.of(new Text(open), afterOpen);
            }
            return ParsedInline.none();
        }

        private String delimiter(Scanner scanner) {
            if (scanner.next("\\(")) return "\\)";
            if (scanner.next("\\[")) return "\\]";
            if (scanner.peekPreviousCodePoint() == '$') return null;
            if (scanner.next("$$")) return "$$";
            if (scanner.next("$") && !Character.isWhitespace(scanner.peek())) return "$";
            return null;
        }
    }

    private record FormulaRenderer(HtmlWriter writer) implements NodeRenderer {
        @Override
        public Set<Class<? extends Node>> getNodeTypes() {
            return Set.of(Formula.class, FormulaBlock.class);
        }

        @Override
        public void render(Node node) {
            if (node instanceof FormulaBlock) {
                writer.line();
                writer.tag("p");
                if (node.getFirstChild() instanceof Text text) writer.text(text.getLiteral());
                else render(node.getFirstChild());
                writer.tag("/p");
                writer.line();
                return;
            }
            Formula formula = (Formula) node;
            writer.tag("span", Map.of("class", formula.display ? "sprig-math display" : "sprig-math"));
            writer.text(formula.source);
            writer.tag("/span");
        }
    }
}
