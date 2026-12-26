function run(ctx) {
  const body = ctx.args.excerpt;
  const text = "## 核心观点\n" + ctx.args.point + "\n\n## 原摘录\n" + body;
  return { text: text, outputs: { layout: text, lines: body.split("\n").length } };
}
