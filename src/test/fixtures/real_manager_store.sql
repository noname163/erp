BEGIN;
UPDATE customer_order SET status='CONFIRMED',expected_delivery_date=(SELECT delivery_date FROM delivery WHERE id=1) WHERE order_code='ORD-2026-0002';
INSERT INTO customer_portal_quote(id,customer_id,address_id,pricing_date,expires_at,snapshot)
SELECT '00000000-0000-0000-0000-000000000001',customer_id,1,expected_delivery_date,now()+interval '1 day','{"delivery":{"addressLine":"Fixture address"}}'::jsonb FROM customer_order WHERE order_code='ORD-2026-0002';
INSERT INTO customer_portal_request(quote_id,customer_id,idempotency_key,placed_at,status,canonical_order_id,order_code,confirmed_date)
SELECT '00000000-0000-0000-0000-000000000001',customer_id,'fixture-request',now(),'CONFIRMED',id,order_code,expected_delivery_date FROM customer_order WHERE order_code='ORD-2026-0002';
INSERT INTO bread_delivery(id,delivery_code,delivery_id,customer_id,employee_ref,identity_source,company_ref,delivery_date,status,version,created_by,updated_by)
SELECT 1,'CROSS-STOP',1,customer_id,'fixture-driver','ERP_HR','test-company',expected_delivery_date,'DRAFT',0,'fixture','fixture' FROM customer_order WHERE order_code='ORD-2026-0002';
INSERT INTO portal_order_delivery_link(allocation_id,request_id,order_item_id,bread_delivery_id)
SELECT a.id,r.id,a.order_item_id,1 FROM customer_portal_request r JOIN delivery_customer_allocation a ON a.order_id=r.canonical_order_id WHERE r.idempotency_key='fixture-request';
COMMIT;
