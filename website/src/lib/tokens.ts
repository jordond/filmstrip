export function tokenValue(tokensCss: string, name: string): string {
  const value = new RegExp(`--${name}:\\s*([^;]+);`).exec(tokensCss)?.[1]
  if (value === undefined) throw new Error(`No token --${name} in tokens.css`)
  return value.trim()
}
