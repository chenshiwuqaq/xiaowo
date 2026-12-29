export function recoveryProblem(question: string, answer: string, password: string, account: string, email?: string | null) {
  const value = answer.trim()
  if (question.trim().length < 4 || question.trim().length > 80) return '密保问题须为 4–80 个字符'
  if ([...value].length < 6 || value.length > 64 || new TextEncoder().encode(value).length > 72)
    return '答案至少 6 个字符，最多 72 字节（约 24 个汉字）'
  if (question.includes(value) || (password && question.includes(password))) return '请勿在公开问题中写入答案或密码'
  if (value === password.trim() || [account, email].some((s) => s?.trim().toLowerCase() === value.toLowerCase()))
    return '请使用与账号、邮箱和密码不同的独立答案'
  return ''
}
