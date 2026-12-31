insert into READING_STATS_HOURLY (USER_ID, DAY, HOUR, MODE, DURATION_MS, SESSION_COUNT)
select USER_ID,
       date(STARTED_AT, 'localtime'),
       cast(strftime('%H', STARTED_AT, 'localtime') as int),
       MODE,
       sum(DURATION_MS),
       count(*)
from READING_SESSION
where DURATION_MS > 0
group by USER_ID, date(STARTED_AT, 'localtime'), cast(strftime('%H', STARTED_AT, 'localtime') as int), MODE;
