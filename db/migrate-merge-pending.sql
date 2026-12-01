-- 세션 상태 MERGE_PENDING(처리 대기) 추가 (Postgres). 여러 번 실행해도 안전하다.
-- ddl-auto: update 는 enum 칸의 허용 값 제약(sessions_status_check)을 새 값에 맞춰 바꾸지 않는다.
-- 그대로 두면 큰 세션을 처리 대기로 바꾸는 순간 DB 가 거절하고, 합치기 실패로 세 번 센 뒤 FAILED 가 된다.
--
-- 실행 시점: 새 앱을 띄우기 전. 제약이 없거나 이미 MERGE_PENDING 이 들어 있으면 아무것도 바꾸지 않는다.

-- 0. 미리 보기: 지금 걸린 제약 (없으면 결과 없음)
SELECT conname, pg_get_constraintdef(oid)
FROM pg_constraint
WHERE conrelid = 'sessions'::regclass AND contype = 'c' AND pg_get_constraintdef(oid) LIKE '%status%';

BEGIN;

DO $$
DECLARE
    con record;
BEGIN
    -- status 칸의 허용 값 제약 중 MERGE_PENDING 이 없는 것만 지운다
    FOR con IN
        SELECT conname
        FROM pg_constraint
        WHERE conrelid = 'sessions'::regclass
          AND contype = 'c'
          AND pg_get_constraintdef(oid) LIKE '%status%'
          AND pg_get_constraintdef(oid) NOT LIKE '%MERGE_PENDING%'
    LOOP
        EXECUTE format('ALTER TABLE sessions DROP CONSTRAINT %I', con.conname);
        RAISE NOTICE '제약 % 삭제', con.conname;
    END LOOP;

    IF NOT EXISTS (
        SELECT 1 FROM pg_constraint
        WHERE conrelid = 'sessions'::regclass AND conname = 'sessions_status_check'
    ) THEN
        ALTER TABLE sessions ADD CONSTRAINT sessions_status_check CHECK (
            status IN ('COLLECTING', 'READY', 'ANALYZING', 'COMPLETED', 'FAILED', 'MERGE_PENDING'));
        RAISE NOTICE '제약 sessions_status_check 추가 (MERGE_PENDING 포함)';
    END IF;
END $$;

COMMIT;

-- 확인: MERGE_PENDING 이 들어간 제약 한 줄
SELECT conname, pg_get_constraintdef(oid)
FROM pg_constraint
WHERE conrelid = 'sessions'::regclass AND contype = 'c' AND pg_get_constraintdef(oid) LIKE '%status%';
