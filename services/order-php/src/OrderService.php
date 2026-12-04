<?php
declare(strict_types=1);

namespace Shop;

/**
 * Places and reads orders. Placing an order happens in one transaction: product rows
 * are locked, stock is checked and reduced, the order and its items are written, and a
 * notification is queued for notification-node.
 */
final class OrderService
{
    public function __construct(private \PDO $db)
    {
    }

    /**
     * Checks the order request: 1 to 20 lines, positive whole product ids, quantity 1 to 99,
     * no product twice. Returns the lines as [product_id => quantity].
     */
    public static function validate(array $body): array
    {
        $items = $body['items'] ?? null;
        if (!is_array($items) || count($items) === 0 || count($items) > 20) {
            throw new \InvalidArgumentException('items must be a list of 1 to 20 lines');
        }
        $lines = [];
        foreach ($items as $item) {
            $id = $item['product_id'] ?? null;
            $qty = $item['quantity'] ?? null;
            if (!is_int($id) || $id < 1 || !is_int($qty) || $qty < 1 || $qty > 99) {
                throw new \InvalidArgumentException('each line needs a whole product_id and a quantity from 1 to 99');
            }
            if (isset($lines[$id])) {
                throw new \InvalidArgumentException('product ' . $id . ' appears twice');
            }
            $lines[$id] = $qty;
        }
        $key = $body['request_key'] ?? null;
        if ($key !== null && (!is_string($key) || strlen($key) > 80)) {
            throw new \InvalidArgumentException('request_key must be text of up to 80 characters');
        }
        return $lines;
    }

    /** @return array{0:int,1:array} HTTP status and body */
    public function place(int $userId, array $lines, ?string $requestKey, string $servedBy): array
    {
        $this->db->beginTransaction();
        try {
            if ($requestKey !== null) {
                $existing = $this->db->prepare('SELECT id FROM orders WHERE request_key = ? AND user_id = ?');
                $existing->execute([$requestKey, $userId]);
                $found = $existing->fetchColumn();
                if ($found !== false) {
                    $this->db->rollBack();
                    return [200, ['order' => $this->find($userId, (int) $found), 'replayed' => true, 'served_by' => $servedBy]];
                }
            }
            $ids = array_keys($lines);
            sort($ids);
            $marks = implode(',', array_fill(0, count($ids), '?'));
            $stmt = $this->db->prepare("SELECT id, name, price_paise, stock FROM products WHERE active AND id IN ($marks) ORDER BY id FOR UPDATE");
            $stmt->execute($ids);
            $products = [];
            foreach ($stmt->fetchAll() as $row) {
                $products[(int) $row['id']] = $row;
            }
            $total = 0;
            foreach ($lines as $id => $qty) {
                if (!isset($products[$id])) {
                    $this->db->rollBack();
                    return [404, ['error' => 'product ' . $id . ' not found']];
                }
                if ((int) $products[$id]['stock'] < $qty) {
                    $this->db->rollBack();
                    return [409, ['error' => 'not enough stock for ' . $products[$id]['name']]];
                }
                $total += (int) $products[$id]['price_paise'] * $qty;
            }
            $insert = $this->db->prepare('INSERT INTO orders (user_id, status, total_paise, request_key) VALUES (?, \'PENDING\', ?, ?) RETURNING id');
            $insert->execute([$userId, $total, $requestKey]);
            $orderId = (int) $insert->fetchColumn();
            $item = $this->db->prepare('INSERT INTO order_items (order_id, product_id, quantity, unit_price_paise) VALUES (?, ?, ?, ?)');
            $stock = $this->db->prepare('UPDATE products SET stock = stock - ?, updated_at = now() WHERE id = ?');
            foreach ($lines as $id => $qty) {
                $item->execute([$orderId, $id, $qty, $products[$id]['price_paise']]);
                $stock->execute([$qty, $id]);
            }
            $notify = $this->db->prepare("INSERT INTO notifications (kind, recipient, subject, body)
                SELECT 'ORDER_PLACED', email, ?, ? FROM users WHERE id = ?");
            $notify->execute(['Order ' . $orderId . ' placed', sprintf('Your order total is %.2f INR.', $total / 100), $userId]);
            $this->db->commit();
            return [201, ['order' => $this->find($userId, $orderId), 'replayed' => false, 'served_by' => $servedBy]];
        } catch (\Throwable $e) {
            if ($this->db->inTransaction()) {
                $this->db->rollBack();
            }
            throw $e;
        }
    }

    public function find(int $userId, int $orderId): ?array
    {
        $stmt = $this->db->prepare('SELECT id, status, total_paise, currency, created_at FROM orders WHERE id = ? AND user_id = ?');
        $stmt->execute([$orderId, $userId]);
        $order = $stmt->fetch();
        if ($order === false) {
            return null;
        }
        $items = $this->db->prepare('SELECT i.product_id, p.name, i.quantity, i.unit_price_paise FROM order_items i
            JOIN products p ON p.id = i.product_id WHERE i.order_id = ? ORDER BY i.id');
        $items->execute([$orderId]);
        $order['items'] = $items->fetchAll();
        return $order;
    }

    public function listFor(int $userId): array
    {
        $stmt = $this->db->prepare('SELECT id, status, total_paise, currency, created_at FROM orders WHERE user_id = ? ORDER BY id DESC LIMIT 50');
        $stmt->execute([$userId]);
        return $stmt->fetchAll();
    }
}
