alter table LIBRARY
  add column CATEGORY varchar;

update LIBRARY
set CATEGORY = NAME;
