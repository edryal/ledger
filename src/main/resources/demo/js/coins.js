// Draws the routes between accounts and the coins that travel along them, on two canvases: routes behind the page's
// elements, coins in front. Thousands of moving elements
// would be slow as HTML, on a canvas they're only circles.

export const TRAVEL_MILLIS = 800;
const COIN_INTERVAL_MILLIS = 40;
const MAX_COINS = 1500;

export class Coins {

    #routesCanvas = null;
    #coinsCanvas = null;
    #width = 0;
    #height = 0;
    #places = new Map();
    #routes = [];
    #colors = null;
    #coins = [];
    #frame = null;

    /**
     * Call it again when the places or the colors change. Coins on their way keep flying.
     *
     * @param places Map of account ID to {x, y, kind}, x and y from 0 to 1.
     * @param routes [[fromId, toId]]
     */
    attach(routesCanvas, coinsCanvas, places, routes) {
        this.#routesCanvas = routesCanvas;
        this.#coinsCanvas = coinsCanvas;
        this.#places = places;
        this.#routes = routes;
        // The computed style has the values of the CSS variables in the current theme.
        this.#colors = getComputedStyle(coinsCanvas);
        const observer = new ResizeObserver(() => this.#resize());
        observer.observe(coinsCanvas);
        this.#resize();
        this.#frame ??= requestAnimationFrame((time) => this.#draw(time));
        return () => {
            observer.disconnect();
            cancelAnimationFrame(this.#frame);
            this.#frame = null;
            this.#coinsCanvas = null;
        };
    }

    /** @param moves [{from, to, amount}], more money sends more coins */
    play(moves) {
        if (!this.#coinsCanvas || matchMedia("(prefers-reduced-motion: reduce)").matches) return;
        const now = performance.now();
        for (const { from, to, amount } of moves) {
            if (!this.#places.has(from) || !this.#places.has(to)) continue;
            const count = Math.min(18, Math.round(3 + 6 * Math.log10(1 + amount / 100)));
            for (let i = 0; i < count && this.#coins.length < MAX_COINS; i++) {
                this.#coins.push({
                    from,
                    to,
                    startsAt: now + i * COIN_INTERVAL_MILLIS,
                    sideways: (Math.random() - 0.5) * 22,
                    radius: 2.6 + Math.random() * 2,
                });
            }
        }
        this.#frame ??= requestAnimationFrame((time) => this.#draw(time));
    }

    #resize() {
        this.#width = this.#coinsCanvas.clientWidth;
        this.#height = this.#coinsCanvas.clientHeight;
        // As many canvas pixels as real ones keep the lines sharp, also when the browser is zoomed in.
        const scale = devicePixelRatio || 1;
        for (const canvas of [this.#routesCanvas, this.#coinsCanvas]) {
            canvas.width = this.#width * scale;
            canvas.height = this.#height * scale;
            canvas.getContext("2d").setTransform(scale, 0, 0, scale, 0, 0);
        }
        this.#drawRoutes(this.#routesCanvas.getContext("2d"));
    }

    #draw(now) {
        this.#frame = null;
        const context = this.#coinsCanvas.getContext("2d");
        context.clearRect(0, 0, this.#width, this.#height);

        this.#coins = this.#coins.filter((coin) => now < coin.startsAt + TRAVEL_MILLIS);
        for (const coin of this.#coins) this.#drawCoin(context, coin, now);
        if (this.#coins.length > 0) this.#frame = requestAnimationFrame((time) => this.#draw(time));
    }

    #drawRoutes(context) {
        context.clearRect(0, 0, this.#width, this.#height);
        context.strokeStyle = this.#colors.getPropertyValue("--route");
        context.lineWidth = 1.5;
        for (const [from, to] of this.#routes) {
            const { start, control, end } = this.#curve(from, to);
            context.beginPath();
            context.moveTo(start.x, start.y);
            context.quadraticCurveTo(control.x, control.y, end.x, end.y);
            context.stroke();
        }
    }

    #drawCoin(context, coin, now) {
        const progress = (now - coin.startsAt) / TRAVEL_MILLIS;
        if (progress < 0) return;
        context.fillStyle = this.#colors.getPropertyValue("--" + this.#places.get(coin.to).kind);
        // The coin and a short tail behind it.
        for (let step = 0; step < 4; step++) {
            const at = progress - step * 0.025;
            if (at < 0) break;
            const { x, y } = this.#pointAt(coin, easeInOut(at));
            context.globalAlpha = 0.95 / (1 + step * 1.6);
            context.beginPath();
            context.arc(x, y, coin.radius * (1 - step * 0.16), 0, 2 * Math.PI);
            context.fill();
        }
        context.globalAlpha = 1;
    }

    #pointAt(coin, t) {
        const { start, control, end } = this.#curve(coin.from, coin.to);
        const along = (axis) => (1 - t) ** 2 * start[axis] + 2 * (1 - t) * t * control[axis] + t ** 2 * end[axis];
        // Coins spread out in the middle of the way and meet again at the end.
        const spread = coin.sideways * Math.sin(Math.PI * t);
        const length = Math.hypot(end.x - start.x, end.y - start.y) || 1;
        return {
            x: along("x") - spread * (end.y - start.y) / length,
            y: along("y") + spread * (end.x - start.x) / length,
        };
    }

    // The same curve both ways, so money that comes back takes the route it went.
    #curve(from, to) {
        const start = this.#pixels(from);
        const end = this.#pixels(to);
        const control = { x: (start.x + end.x) / 2, y: (start.y + end.y) / 2 - Math.abs(end.x - start.x) * 0.12 };
        return { start, control, end };
    }

    #pixels(accountId) {
        const { x, y } = this.#places.get(accountId);
        return { x: x * this.#width, y: y * this.#height };
    }
}

const easeInOut = (t) => (t < 0.5 ? 2 * t * t : 1 - (2 - 2 * t) ** 2 / 2);
