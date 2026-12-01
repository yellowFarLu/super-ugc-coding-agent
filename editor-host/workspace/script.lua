local hp = 100

function dealDamage(amount)
  hp = hp - amount
  if hp <= 0 then
    print("角色死亡")
  end
  return hp
end

function ShowUI()
  mainPanel.visible = true
end
