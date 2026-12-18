import java.util.*; // Condensed stock exchange simulator (money in cents). Run: java StockSim.java
public class StockSim {
    enum Side { BUY, SELL; Side opp() { return this == BUY ? SELL : BUY; } }
    enum Tier { BASIC(50), SILVER(25), GOLD(10); final int bps; Tier(int b) { bps = b; } long fee(long n) { return n * bps / 10000; } }   // brokerage by tier
    static String $(long c) { return String.format("%.2f", c / 100.0); }
    record Trade(int id, String sym, Trader buyer, Trader seller, long qty, long px) {}
    interface Observer { default void onTrade(Trade t) {} default void onPrice(Stock s, long px) {} }   // Observer pattern
    static class Portfolio {   // cash, locked cash, positions {qty, lockedQty, cost}, P&L, history
        long cash, held, capital, realized, fees; final Map<Stock, long[]> pos = new LinkedHashMap<>(); final List<String> history = new ArrayList<>();
        long[] p(Stock s) { return pos.computeIfAbsent(s, k -> new long[3]); }
        void grant(Stock s, long q) { p(s)[0] += q; p(s)[2] += q * s.last; capital += q * s.last; }   // initial shares count as capital, not profit
        long value() { long v = cash; for (var e : pos.entrySet()) v += e.getValue()[0] * e.getKey().last; return v; }
        long unrealized() { return value() - cash - pos.values().stream().mapToLong(a -> a[2]).sum(); }
        void trade(boolean buy, Stock s, long q, long px, long fee) {
            long[] a = p(s); long n = px * q, basis = buy ? n : a[0] == q ? a[2] : a[2] * q / a[0]; a[0] += buy ? q : -q; a[2] += buy ? n : -basis; cash += buy ? -n - fee : n - fee; fees += fee;
            if (!buy) realized += n - basis; history.add((buy ? "BUY  " : "SELL ") + s.sym + " " + q + " @ " + $(px) + " fee " + $(fee)); } }
    static class Trader implements Observer {
        final String name; final Tier tier; final Portfolio p = new Portfolio(); final List<String> notes = new ArrayList<>(); final List<Object[]> alerts = new ArrayList<>();
        Trader(String n, Tier t, long cash) { name = n; tier = t; p.cash = p.capital = cash; } public String toString() { return name; }
        void watch(Stock s, boolean above, long lvl) { alerts.add(new Object[]{s, above, lvl}); }   // bonus: price alerts
        public void onPrice(Stock s, long px) { alerts.removeIf(a -> a[0] == s && ((boolean) a[1] ? px >= (long) a[2] : px <= (long) a[2]) && notes.add("ALERT " + s.sym + " hit " + $(px))); } }
    static class Stock {   // order book: best price first, FIFO queue per price level = price-time priority
        final String sym; long last; final TreeMap<Long, ArrayDeque<Limit>> bids = new TreeMap<>(Comparator.reverseOrder()), asks = new TreeMap<>(); Stock(String s, long p) { sym = s; last = p; }
        TreeMap<Long, ArrayDeque<Limit>> side(Side s) { return s == Side.BUY ? bids : asks; } }
    static abstract class Order {   // polymorphism: Market / Limit / Stop override accepts(), holdPx(), route()
        int id; final Trader t; final Stock s; final Side side; final long qty; long filled, hold; String status = "NEW";
        Order(Trader t, Stock s, Side d, long q) { this.t = t; this.s = s; side = d; qty = q; } long left() { return qty - filled; }
        abstract boolean accepts(long px); long holdPx() { return 0; } abstract void route(Exchange x);   // may trade at a resting price? / price to lock funds at / what next
        public String toString() { return "#" + id + " " + getClass().getSimpleName() + " " + side + " " + qty + " " + s.sym + " [" + status + " " + filled + "/" + qty + "]"; } }
    static class Market extends Order { Market(Trader t, Stock s, Side d, long q) { super(t, s, d, q); } boolean accepts(long px) { return true; } void route(Exchange x) { x.sweep(this); } }
    static class Limit extends Order { final long price; Limit(Trader t, Stock s, Side d, long q, long px) { super(t, s, d, q); price = px; } long holdPx() { return price; }
        boolean accepts(long p) { return side == Side.BUY ? p <= price : p >= price; } void route(Exchange x) { x.match(this); if (left() > 0) { s.side(side).computeIfAbsent(price, k -> new ArrayDeque<>()).addLast(this); if (filled == 0) status = "OPEN"; } } }
    static class Stop extends Order { final long stop; boolean triggered; Stop(Trader t, Stock s, Side d, long q, long px) { super(t, s, d, q); stop = px; } boolean accepts(long px) { return true; }
        long holdPx() { return triggered ? 0 : stop; } boolean hit() { return side == Side.BUY ? s.last >= stop : s.last <= stop; } void route(Exchange x) { if (hit()) x.trigger(this); else { status = "PENDING"; x.stops.add(this); } } }
    static class Exchange {
        final List<Stop> stops = new ArrayList<>(); final List<Trade> trades = new ArrayList<>(); final List<Observer> obs = new ArrayList<>(); int nextId = 1; long cost(Trader t, long n) { return n + t.tier.fee(n); }
        Order submit(Order o) {
            o.id = nextId++; String err = validate(o); if (err != null) { o.status = "REJECTED: " + err; return o; }
            o.route(this); for (Stop h; (h = stops.stream().filter(Stop::hit).findFirst().orElse(null)) != null; ) { stops.remove(h); trigger(h); } return o; }
        String validate(Order o) {   // check funds / holdings, then lock them so they can't back two orders; returns an error or null
            Portfolio p = o.t.p; long[] pos = p.p(o.s); long hp = o.holdPx(), need = 0, left = o.qty, free = pos[0] - pos[1];
            if (o.side == Side.SELL) { if (free < o.qty) return "insufficient shares (free " + free + ")"; if (hp > 0) { pos[1] += o.qty; o.hold = o.qty; } return null; }
            if (hp > 0) need = cost(o.t, hp * o.qty); else for (var lvl : o.s.asks.values()) for (Limit r : lvl) { long k = Math.min(left, r.left()); need += cost(o.t, r.price * k); left -= k; }   // market buy: walk the book
            if (need == 0 || p.cash - p.held < need) return need == 0 ? "no liquidity" : "insufficient funds: need " + $(need) + ", free " + $(p.cash - p.held);
            if (hp > 0) { p.held += need; o.hold = need; } return null; }
        void unlock(Order x, long q) {   // release the lock covered by a fill of q (q < 0 = everything)
            long r = q < 0 ? x.hold : Math.min(x.hold, x.side == Side.SELL ? q : cost(x.t, x.holdPx() * q)); x.hold -= r; if (x.side == Side.SELL) x.t.p.p(x.s)[1] -= r; else x.t.p.held -= r; }
        void match(Order o) {   // trades execute at the resting order's price
            for (var m = o.s.side(o.side.opp()); o.left() > 0 && !m.isEmpty() && o.accepts(m.firstKey()); ) {
                var dq = m.firstEntry().getValue(); Limit r = dq.peekFirst(); long px = r.price, q = Math.min(o.left(), r.left()), n = px * q; Order b = o.side == Side.BUY ? o : r, s = b == o ? r : o;
                unlock(b, q); unlock(s, q); b.t.p.trade(true, o.s, q, px, b.t.tier.fee(n)); s.t.p.trade(false, o.s, q, px, s.t.tier.fee(n));
                for (Order x : List.of(o, r)) { x.filled += q; x.status = x.left() == 0 ? "FILLED" : "PARTIAL"; if (x.left() == 0) unlock(x, -1); }
                if (r.left() == 0) { dq.pollFirst(); if (dq.isEmpty()) m.pollFirstEntry(); }
                Trade t = new Trade(trades.size() + 1, o.s.sym, b.t, s.t, q, px); trades.add(t); long old = o.s.last; o.s.last = px;
                obs.forEach(ob -> ob.onTrade(t)); if (old != px) obs.forEach(ob -> ob.onPrice(o.s, px)); } }
        void sweep(Order o) { match(o); if (o.left() > 0) { unlock(o, -1); o.status = "CANCELLED: no more liquidity"; } }   // market orders never rest
        void trigger(Stop s) { unlock(s, -1); s.triggered = true; String e = validate(s); if (e != null) s.status = "REJECTED on trigger: " + e; else sweep(s); } }   // a triggered stop becomes a market order
    public static void main(String[] args) {
        Exchange ex = new Exchange(); Stock acme = new Stock("ACME", 10000); Side B = Side.BUY, S = Side.SELL;
        Trader alice = new Trader("Alice", Tier.GOLD, 5_000_000), bob = new Trader("Bob", Tier.BASIC, 5_000_000), carol = new Trader("Carol", Tier.SILVER, 2_000_000);
        carol.p.grant(acme, 300); bob.p.grant(acme, 100); alice.watch(acme, true, 10100); alice.watch(acme, false, 9900);
        ex.obs.addAll(List.of(alice, bob, carol, new Observer() { public void onTrade(Trade t) { System.out.println("  TAPE " + t); } }));
        List<Order> orders = List.of(new Limit(carol, acme, S, 50, 10100), new Limit(bob, acme, S, 50, 10100), new Limit(carol, acme, S, 100, 10300), new Market(alice, acme, B, 70),   // price-time priority
                new Limit(alice, acme, B, 10_000, 10000), new Limit(alice, acme, S, 500, 12000), new Stop(alice, acme, S, 40, 9900),                                          // two rejections, then a stop-loss
                new Limit(bob, acme, B, 30, 9950), new Limit(bob, acme, B, 60, 9850), new Limit(carol, acme, S, 40, 9850));                                                   // price falls through the stop
        orders.forEach(o -> System.out.println("  " + ex.submit(o))); System.out.println("  stop now: " + orders.get(6)); alice.notes.forEach(System.out::println); alice.p.history.forEach(System.out::println);
        for (Trader t : List.of(alice, bob, carol)) System.out.println(t + ": value " + $(t.p.value()) + " realized " + $(t.p.realized) + " unrealized " + $(t.p.unrealized()) + " fees " + $(t.p.fees) + " | P&L identity holds: " + (t.p.value() - t.p.capital == t.p.realized + t.p.unrealized() - t.p.fees)); }
}
