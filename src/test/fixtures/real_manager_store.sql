BEGIN;
INSERT INTO bread_delivery(id,delivery_code,delivery_id,customer_id,employee_ref,identity_source,company_ref,delivery_date,status,confirmed_at,version,created_by,updated_by)
VALUES (1,'CROSS-STOP',1,1,'fixture-driver','ERP_HR','test-company',current_date,'CONFIRMED',now(),1,'fixture','fixture');
INSERT INTO bread_delivery_item(bread_delivery_id,product_id,delivered_quantity,exchanged_quantity,returned_quantity,sold_quantity,unit_price_snapshot,line_amount)
VALUES (1,1,10,1,0,9,100,900);
INSERT INTO delivery_payment(bread_delivery_id,payment_method,amount,created_by) VALUES(1,'CASH',50,'fixture-driver');
INSERT INTO delivery_reconciliation(bread_delivery_id,sales_amount,paid_amount,difference_amount,payment_status,review_status,discrepancy_reason)
VALUES(1,900,50,850,'UNDERPAID','PENDING_REVIEW','Fixture short');
COMMIT;
