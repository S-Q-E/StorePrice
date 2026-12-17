-- StorePrice, этап 7: атомарный импорт каталога из CSV.
-- Применять после 202611130005_push_notifications.sql.
--
-- Все строки вставляются в одной транзакции: при ошибке в любой строке
-- предыдущие вставки и записи аудита откатываются. Права проверяет сервер,
-- а не клиент.

create or replace function public.import_products(
    p_rows jsonb,
    p_device_id text default null
)
returns integer
language plpgsql
security definer
set search_path = ''
as $$
declare
    v_row jsonb;
    v_line integer := 0;
    v_count integer := 0;
    v_name text;
    v_barcode text;
    v_price_text text;
    v_price numeric;
begin
    if not public.current_user_is_admin() then
        raise exception using
            errcode = '42501',
            message = 'Импортировать каталог может только администратор';
    end if;

    if p_rows is null or jsonb_typeof(p_rows) <> 'array' then
        raise exception using
            errcode = '22023',
            message = 'Некорректный список товаров для импорта';
    end if;

    if jsonb_array_length(p_rows) = 0 then
        raise exception using
            errcode = '22023',
            message = 'Файл не содержит товаров';
    end if;

    if jsonb_array_length(p_rows) > 5000 then
        raise exception using
            errcode = '22023',
            message = 'Слишком много товаров в одном импорте: максимум 5000';
    end if;

    perform set_config('storeprice.device_id', coalesce(p_device_id, ''), true);

    for v_row in select value from jsonb_array_elements(p_rows) loop
        v_line := v_line + 1;

        v_name := btrim(coalesce(v_row ->> 'name', ''));
        if v_name = '' then
            raise exception using
                errcode = '22023',
                message = format('Строка %s: не указано название товара', v_line);
        end if;

        v_price_text := btrim(coalesce(v_row ->> 'price_kzt', ''));
        if v_price_text !~ '^[0-9]+$' then
            raise exception using
                errcode = '22023',
                message = format('Строка %s: цена должна быть целым неотрицательным числом', v_line);
        end if;

        begin
            v_price := v_price_text::numeric;
        exception
            when numeric_value_out_of_range then
                raise exception using
                    errcode = '22023',
                    message = format('Строка %s: цена слишком большая', v_line);
        end;

        if v_price > 100000000 then
            raise exception using
                errcode = '22023',
                message = format('Строка %s: цена не должна превышать 100 000 000 тенге', v_line);
        end if;

        v_barcode := nullif(btrim(coalesce(v_row ->> 'barcode', '')), '');
        if v_barcode is not null and char_length(v_barcode) > 64 then
            raise exception using
                errcode = '22023',
                message = format('Строка %s: штрихкод длиннее 64 символов', v_line);
        end if;

        begin
            insert into public.products (name, price_kzt, barcode)
            values (v_name, v_price::bigint, v_barcode);
        exception
            when unique_violation then
                if v_barcode is not null then
                    raise exception using
                        errcode = '23505',
                        message = format(
                            'Строка %s: штрихкод "%s" уже используется активным товаром',
                            v_line,
                            v_barcode
                        );
                end if;
                raise;
        end;

        v_count := v_count + 1;
    end loop;

    return v_count;
end;
$$;

comment on function public.import_products(jsonb, text) is
    'Атомарно создаёт товары из CSV для активного администратора; при любой ошибке откатывает весь импорт.';

revoke all on function public.import_products(jsonb, text) from public, anon;
grant execute on function public.import_products(jsonb, text) to authenticated;

-- Новый RPC должен попасть в schema cache PostgREST.
notify pgrst, 'reload schema';
