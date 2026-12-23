function run(ctx) {
  const term = ctx.args.term.trim();
  if (!term) return { text: "请提供要统计的术语" };
  const body = ctx.note.content || "";
  const hits = body.split(term).length - 1;
  const lines = body.split("\n").filter(line => line.includes(term)).length;
  return {
    text: "「" + term + "」共出现 " + hits + " 次，分布在 " + lines + " 行。",
    ui: {
      title: "全文统计",
      columns: ["术语", "次数", "命中行数"],
      rows: [[term, String(hits), String(lines)]]
    }
  };
}
