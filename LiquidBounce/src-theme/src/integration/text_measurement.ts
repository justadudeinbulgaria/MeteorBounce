const canvas = document.createElement("canvas");
const context = canvas.getContext("2d")!!;

const textWidthCache = new Map<string, number>();
const MAX_CACHE_SIZE = 2500;

export function getTextWidth(text: string, font: string): number {
    const key = `${font}__${text}`;
    const cached = textWidthCache.get(key);
    if (cached !== undefined) return cached;

    context.font = font;
    const width = context.measureText(text).width;
    if (textWidthCache.size >= MAX_CACHE_SIZE) {
        textWidthCache.clear();
    }
    textWidthCache.set(key, width);
    return width;
}